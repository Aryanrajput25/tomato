package com.tomato;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.*;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.env.*;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "JWT_SECRET=integration-test-secret-with-at-least-32-bytes",
      "PAYMENT_WEBHOOK_SECRET=whsec_aiopen_r2_test",
      "EVAL_MODE_ENABLED=true",
      "WORKERS_ENABLED=false",
      "RATE_LIMIT_ENABLED=false",
      "server.forward-headers-strategy=framework",
      "server.shutdown=immediate"
    })
@Testcontainers
@org.springframework.test.annotation.DirtiesContext(
    classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
class BackendTest {
  @Test
  void openApiUsesHttpsForwardedByTheTrustedProxy() throws Exception {
    var response =
        request(
            "GET",
            "/v3/api-docs",
            null,
            null,
            Map.of(
                "X-Forwarded-Proto",
                "https",
                "X-Forwarded-Host",
                "proxy.example.test",
                "X-Forwarded-Port",
                "443"));
    assertEquals(200, response.statusCode());
    assertEquals(
        "https://proxy.example.test",
        json.readTree(response.body()).get("servers").get(0).get("url").asText());
    var direct = request("GET", "/v3/api-docs", null, null, Map.of());
    assertEquals(
        "http://localhost:" + port,
        json.readTree(direct.body()).get("servers").get(0).get("url").asText());
  }

  @Container
  static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

  @Container
  static GenericContainer<?> redisContainer =
      new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);

  @DynamicPropertySource
  static void config(DynamicPropertyRegistry r) {
    r.add("spring.datasource.url", postgres::getJdbcUrl);
    r.add("spring.datasource.username", postgres::getUsername);
    r.add("spring.datasource.password", postgres::getPassword);
    r.add("spring.data.redis.host", redisContainer::getHost);
    r.add("spring.data.redis.port", () -> redisContainer.getMappedPort(6379));
  }

  @Autowired Db db;
  @Autowired Accounts accounts;
  @Autowired Ops ops;

  @org.springframework.boot.test.mock.mockito.SpyBean
  org.springframework.jdbc.core.JdbcTemplate querySpy;

  @Autowired Orders orders;
  @Autowired Evaluation evaluation;
  @Autowired Locations locations;
  @Autowired Dispatch dispatch;
  @Autowired Payments payments;
  @Autowired Support support;
  @Autowired Tracking tracking;
  @Autowired Tokens tokens;
  @Autowired ObjectMapper json;
  @Autowired Redis redis;
  @Autowired ConfigurableEnvironment env;
  @Autowired OrderRepository repository;
  @LocalServerPort int port;
  final HttpClient http = HttpClient.newHttpClient();
  Map<String, Object> overrides = new ConcurrentHashMap<>();

  record Fixture(List<Actor> riders, Actor restaurant, Actor customer, Actor stranger) {}

  @AfterAll
  static void stopApplicationBeforeContainers(
      @Autowired org.springframework.data.redis.listener.RedisMessageListenerContainer listener,
      @Autowired
          org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory factory) {
    listener.stop();
    factory.destroy();
  }

  @BeforeEach
  void reset() {
    env.getPropertySources().remove("test-overrides");
    overrides.clear();
    env.getPropertySources().addFirst(new MapPropertySource("test-overrides", overrides));
    for (var sub : tracking.subscribers) sub.emitter().complete();
    tracking.subscribers.clear();
    for (String table :
        List.of(
            "outbox_events",
            "payments",
            "webhook_events",
            "assignments",
            "offers",
            "idempotency",
            "status_history",
            "orders",
            "riders",
            "restaurants",
            "users")) db.update("DELETE FROM " + table);
    redis.command("FLUSHDB");
    dispatch.groupReady = false;
    dispatch.claimCursor = "0-0";
    dispatch.nextStreamPollNanos = 0;
  }

  @AfterEach
  void invariants() {
    for (var sub : tracking.subscribers) sub.emitter().complete();
    tracking.subscribers.clear();
    assertInvariants();
  }

  @SuppressWarnings("unchecked")
  Fixture fixture(int riders, int capacity) {
    var result =
        evaluation.create(
            new Contracts.Eval(riders, 1, 2, new Contracts.Point(12.9716, 77.5946), capacity));
    var rs = (List<Map<String, Object>>) result.get("riders");
    var restaurants = (List<Map<String, Object>>) result.get("restaurants");
    var customers = (List<Map<String, Object>>) result.get("customers");
    return new Fixture(
        rs.stream().map(r -> actor(r, "RIDER")).toList(),
        actor(restaurants.get(0), "RESTAURANT"),
        actor(customers.get(0), "CUSTOMER"),
        actor(customers.get(1), "CUSTOMER"));
  }

  Actor actor(Map<String, Object> row, String role) {
    return new Actor(row.get("id").toString(), role, Instant.now().plusSeconds(86400));
  }

  Contracts.Create input(Fixture f) {
    return new Contracts.Create(
        f.restaurant.id(), new BigDecimal("250.00"), 1, new Contracts.Point(12.976, 77.598));
  }

  String create(Fixture f) {
    return orders.create(f.customer, input(f), Db.id()).order().get("id").toString();
  }

  String ready(Fixture f) {
    String id = create(f);
    pay(id, Db.id(), "250", 0);
    orders.transition(f.restaurant, id, "ACCEPTED");
    orders.transition(f.restaurant, id, "READY");
    return id;
  }

  String signature(String raw, long t) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec("whsec_aiopen_r2_test".getBytes(), "HmacSHA256"));
      return "t=" + t + ",v1=" + HexFormat.of().formatHex(mac.doFinal((t + "." + raw).getBytes()));
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
  }

  Map<String, Object> pay(String order, String event, String amount, long offset) {
    String raw =
        "{\"id\":\""
            + event
            + "\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\""
            + order
            + "\",\"amount\":"
            + amount
            + "}}";
    return payments.webhook(raw, signature(raw, Instant.now().getEpochSecond() + offset));
  }

  HttpResponse<String> request(
      String method, String path, Actor actor, Object body, Map<String, String> headers)
      throws Exception {
    var b =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .timeout(Duration.ofSeconds(15));
    if (actor != null)
      b.header("Authorization", "Bearer " + tokens.issue(actor.id(), actor.role()));
    for (var h : headers.entrySet()) b.setHeader(h.getKey(), h.getValue());
    if (!headers.containsKey("Content-Type")) b.header("Content-Type", "application/json");
    b.method(
        method,
        body == null
            ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(
                body instanceof String s ? s : json.writeValueAsString(body)));
    return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
  }

  List<Object> parallel(int n, java.util.function.IntFunction<Object> task) throws Exception {
    var pool = Executors.newFixedThreadPool(n);
    var barrier = new CyclicBarrier(n);
    try {
      var futures = new ArrayList<Future<Object>>();
      for (int i = 0; i < n; i++) {
        final int index = i;
        futures.add(
            pool.submit(
                () -> {
                  barrier.await(15, TimeUnit.SECONDS);
                  return task.apply(index);
                }));
      }
      var results = new ArrayList<>();
      for (var f : futures) results.add(f.get(40, TimeUnit.SECONDS));
      return results;
    } finally {
      pool.shutdownNow();
    }
  }

  Object attempt(Runnable r) {
    try {
      r.run();
      return "ok";
    } catch (ApiException e) {
      return e.code;
    }
  }

  void assertInvariants() {
    assertEquals(
        0,
        db.count(
            "SELECT COUNT(*) FROM riders WHERE reserved<0 OR active<0 OR"
                + " reserved+active>capacity"));
    assertEquals(
        0,
        db.count(
            "SELECT COUNT(*) FROM (SELECT order_id FROM assignments GROUP BY order_id HAVING"
                + " COUNT(*)>1) x"));
    for (var rider : db.list("SELECT * FROM riders")) {
      String id = Db.str(rider, "id");
      assertEquals(
          Db.num(rider, "reserved"),
          db.count(
              "SELECT COALESCE(SUM(units),0) FROM offers WHERE rider_id=? AND state='PENDING'",
              id));
      assertEquals(
          Db.num(rider, "active"),
          db.count(
              "SELECT COALESCE(SUM(units),0) FROM assignments WHERE rider_id=? AND released=FALSE",
              id));
    }
  }

  Map<String, Object> offer(String order) {
    return db.one("SELECT * FROM offers WHERE order_id=? AND state='PENDING'", order);
  }

  @Test
  void exactContractsAuthenticationOwnershipAndEvaluationGate() throws Exception {
    var response =
        request(
            "POST",
            "/api/eval/actors",
            null,
            Map.of(
                "riders",
                2,
                "restaurants",
                1,
                "customers",
                2,
                "near",
                Map.of("lat", 12.9716, "lng", 77.5946),
                "rider_capacity",
                2),
            Map.of());
    assertEquals(201, response.statusCode());
    assertTrue(json.readTree(response.body()).path("riders").get(0).has("token"));
    var f = fixture(1, 1);
    String order = create(f);
    assertTrue(repository.findById(order).isPresent());
    assertEquals(401, request("GET", "/api/orders/" + order, null, null, Map.of()).statusCode());
    assertEquals(
        403, request("GET", "/api/orders/" + order, f.stranger, null, Map.of()).statusCode());
    assertEquals(
        403,
        request(
                "POST",
                "/api/riders/" + f.riders.get(0).id() + "/location",
                f.customer,
                Map.of("lat", 12, "lng", 77),
                Map.of())
            .statusCode());
    assertEquals(
        422,
        request(
                "POST",
                "/api/orders",
                f.customer,
                Map.of(
                    "restaurant_id",
                    f.restaurant.id(),
                    "total",
                    -1,
                    "delivery_location",
                    Map.of("lat", 12, "lng", 77)),
                Map.of("Idempotency-Key", "x"))
            .statusCode());
    assertEquals(200, request("GET", "/v3/api-docs", null, null, Map.of()).statusCode());
    overrides.put("EVAL_MODE_ENABLED", false);
    assertEquals(
        404,
        request(
                "POST",
                "/api/eval/actors",
                null,
                Map.of("near", Map.of("lat", 12, "lng", 77)),
                Map.of())
            .statusCode());
  }

  @Test
  void simultaneousHttpIdempotencyAndFingerprintConflicts() throws Exception {
    var f = fixture(0, 1);
    String key = Db.id();
    var result =
        parallel(
            16,
            i -> {
              try {
                return request(
                    "POST", "/api/orders", f.customer, input(f), Map.of("Idempotency-Key", key));
              } catch (Exception e) {
                throw new RuntimeException(e);
              }
            });
    Set<String> ids = new HashSet<>();
    long created = 0;
    for (Object item : result) {
      var r = (HttpResponse<?>) item;
      assertTrue(r.statusCode() == 200 || r.statusCode() == 201, r.body().toString());
      if (r.statusCode() == 201) created++;
      ids.add(json.readTree(r.body().toString()).path("id").asText());
    }
    assertEquals(1, created);
    assertEquals(1, ids.size());
    assertEquals(1, db.count("SELECT COUNT(*) FROM orders"));
    assertThrows(
        ApiException.class,
        () ->
            orders.create(
                f.customer,
                new Contracts.Create(
                    f.restaurant.id(), BigDecimal.ONE, 1, input(f).deliveryLocation()),
                key));
  }

  @Test
  void paymentsRawSignatureReplayValidationAndPaidStateMachine() throws Exception {
    var f = fixture(1, 1);
    String order = create(f);
    assertEquals(
        "PAYMENT_REQUIRED",
        assertThrows(ApiException.class, () -> orders.transition(f.restaurant, order, "ACCEPTED"))
            .code);
    assertThrows(ApiException.class, () -> payments.webhook("{}", "t=1,v1=bad"));
    assertThrows(ApiException.class, () -> pay(order, "stale", "250", -301));
    assertThrows(ApiException.class, () -> pay(order, "future", "250", 301));
    assertEquals(
        "AMOUNT_MISMATCH",
        assertThrows(ApiException.class, () -> pay(order, "wrong", "249", 0)).code);
    String raw =
        "{\"id\":\"event\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\""
            + order
            + "\",\"amount\":250}}";
    assertThrows(
        ApiException.class,
        () -> payments.webhook(raw + " ", signature(raw, Instant.now().getEpochSecond())));
    assertEquals(false, pay(order, "event", "250", 0).get("duplicate"));
    assertEquals(true, pay(order, "event", "250.00", 0).get("duplicate"));
    assertEquals(
        "EVENT_CONFLICT",
        assertThrows(ApiException.class, () -> pay(order, "event", "249", 0)).code);
    assertEquals(1, db.count("SELECT COUNT(*) FROM payments"));
    assertThrows(ApiException.class, () -> orders.transition(f.customer, order, "ACCEPTED"));
    assertThrows(ApiException.class, () -> orders.transition(f.restaurant, order, "READY"));
    orders.transition(f.restaurant, order, "ACCEPTED");
    orders.transition(f.restaurant, order, "READY");
    Actor admin = new Actor("admin", "ADMIN", Instant.now().plusSeconds(60));
    assertEquals(
        "RIDER_REQUIRED",
        assertThrows(ApiException.class, () -> orders.transition(admin, order, "PICKED_UP")).code);
    orders.transition(f.customer, order, "CANCELLED");
    assertThrows(ApiException.class, () -> orders.transition(f.restaurant, order, "READY"));
  }

  @Test
  void nearestOfflineAndHeartbeatRestoration() {
    var f = fixture(3, 1);
    var a = f.riders.get(0);
    var b = f.riders.get(1);
    var c = f.riders.get(2);
    locations.ping(a.id(), new Contracts.Point(12.9716, 77.5946));
    locations.ping(b.id(), new Contracts.Point(12.9816, 77.5946));
    redis.template.delete("tomato:location:" + c.id());
    String order = ready(f);
    assertEquals(0, db.count("SELECT COUNT(*) FROM offers"));
    dispatch.dispatch(order);
    assertEquals(a.id(), offer(order).get("rider_id"));
    redis.template.delete("tomato:location:" + a.id());
    assertNull(locations.get(a.id()));
    locations.ping(a.id(), new Contracts.Point(12.9716, 77.5946));
    assertNotNull(locations.get(a.id()));
  }

  @Test
  void concurrentDispatchAndDuplicateAcceptanceCapacityTwo() throws Exception {
    var f = fixture(1, 2);
    String first = ready(f);
    parallel(
        16,
        i -> {
          dispatch.dispatch(first);
          return true;
        });
    assertEquals(1, db.count("SELECT COUNT(*) FROM offers"));
    List<String> ids = new ArrayList<>();
    ids.add(first);
    for (int i = 0; i < 10; i++) ids.add(ready(f));
    parallel(
        ids.size(),
        i -> {
          dispatch.dispatch(ids.get(i));
          return true;
        });
    assertEquals(2, db.count("SELECT COUNT(*) FROM offers WHERE state='PENDING'"));
    var offers = db.list("SELECT * FROM offers");
    for (var offer : offers)
      parallel(10, i -> orders.accept(f.riders.get(0), f.riders.get(0).id(), Db.str(offer, "id")));
    assertEquals(2, db.count("SELECT COUNT(*) FROM assignments"));
    assertInvariants();
    String id = Db.str(offers.get(0), "order_id");
    orders.transition(f.riders.get(0), id, "PICKED_UP");
    assertThrows(ApiException.class, () -> orders.transition(f.customer, id, "CANCELLED"));
    orders.transition(f.riders.get(0), id, "DELIVERED");
    assertThrows(ApiException.class, () -> orders.transition(f.riders.get(0), id, "DELIVERED"));
    assertEquals(1, db.count("SELECT active FROM riders"));
  }

  @Test
  void expiryLateAcceptanceNextRiderAndCapacityOne() {
    var f = fixture(2, 1);
    String order = ready(f);
    dispatch.dispatch(order);
    var old = offer(order);
    String rider = Db.str(old, "rider_id");
    db.update("UPDATE offers SET expires_at=clock_timestamp() WHERE id=?", old.get("id"));
    Actor actor = f.riders.stream().filter(a -> a.id().equals(rider)).findFirst().orElseThrow();
    assertEquals(
        "OFFER_EXPIRED",
        assertThrows(ApiException.class, () -> orders.accept(actor, rider, Db.str(old, "id")))
            .code);
    dispatch.expire(Db.str(old, "id"));
    dispatch.expire(Db.str(old, "id"));
    dispatch.dispatch(order);
    assertNotEquals(rider, offer(order).get("rider_id"));
    orders.transition(f.customer, order, "CANCELLED");
    assertEquals(0, db.count("SELECT SUM(reserved+active) FROM riders"));
  }

  @Test
  void simultaneousAcceptanceExpiryCancellationRaces() throws Exception {
    for (int round = 0; round < 12; round++) {
      var f = fixture(1, 1);
      String id = ready(f);
      dispatch.dispatch(id);
      var offer = offer(id);
      if (round % 2 == 0)
        db.update("UPDATE offers SET expires_at=clock_timestamp() WHERE id=?", offer.get("id"));
      parallel(
          6,
          i ->
              attempt(
                  () -> {
                    if (i % 3 == 0)
                      orders.accept(f.riders.get(0), f.riders.get(0).id(), Db.str(offer, "id"));
                    else if (i % 3 == 1) dispatch.expire(Db.str(offer, "id"));
                    else orders.transition(f.customer, id, "CANCELLED");
                  }));
      assertEquals("CANCELLED", db.order(id, false).get("status"));
      assertInvariants();
    }
  }

  @Test
  void outboxStreamDuplicatesAbandonedRecoveryAndReconciliation() throws Exception {
    var f = fixture(1, 2);
    String order = ready(f);
    assertEquals(0, db.count("SELECT COUNT(*) FROM offers"));
    dispatch.publish();
    dispatch.ensureGroup();
    redis.command(
        "XREADGROUP",
        "GROUP",
        Dispatch.GROUP,
        "dead-worker",
        "COUNT",
        "100",
        "STREAMS",
        Dispatch.STREAM,
        ">");
    Thread.sleep(30);
    redis.command(
        "XCLAIM",
        Dispatch.STREAM,
        Dispatch.GROUP,
        "dead-worker",
        "0",
        Redis.text(
            Redis.array(
                    Redis.array(
                            redis.command(
                                "XPENDING", Dispatch.STREAM, Dispatch.GROUP, "-", "+", "1"))
                        .get(0))
                .get(0)),
        "IDLE",
        "11000");
    dispatch.recover();
    assertEquals(1, db.count("SELECT COUNT(*) FROM offers"));
    redis.command("XADD", Dispatch.STREAM, "*", "order_id", order);
    dispatch.consume();
    assertEquals(1, db.count("SELECT COUNT(*) FROM offers"));
    orders.transition(f.customer, order, "CANCELLED");
    String stranded = ready(f);
    db.update("DELETE FROM outbox_events WHERE order_id=?", stranded);
    dispatch.maintenance();
    dispatch.publish();
    dispatch.consume();
    assertEquals(
        1,
        db.count("SELECT COUNT(*) FROM offers WHERE order_id=? AND state='PENDING'", stranded),
        "order="
            + db.order(stranded, false)
            + " outbox="
            + db.list("SELECT * FROM outbox_events")
            + " riders="
            + db.list("SELECT * FROM riders")
            + " offers="
            + db.list("SELECT * FROM offers"));
    assertEquals(
        0,
        db.count("SELECT COUNT(*) FROM outbox_events WHERE published=FALSE AND kind='DISPATCH'"));
  }

  @Test
  void databaseConstraintsRejectOverloadAndDuplicatePending() {
    var f = fixture(1, 1);
    String id = ready(f);
    dispatch.dispatch(id);
    var offer = offer(id);
    assertThrows(
        org.springframework.dao.DataAccessException.class,
        () -> db.update("UPDATE riders SET active=capacity+1 WHERE id=?", f.riders.get(0).id()));
    assertThrows(
        org.springframework.dao.DataIntegrityViolationException.class,
        () ->
            db.update(
                "INSERT INTO offers(id,order_id,rider_id,units,expires_at)"
                    + " VALUES(?,?,?,?,clock_timestamp())",
                Db.id(),
                id,
                f.riders.get(0).id(),
                1));
  }

  @Test
  void sseInitialMovementStatusAndEta() throws Exception {
    var f = fixture(1, 2);
    String id = ready(f);
    dispatch.dispatch(id);
    orders.accept(f.riders.get(0), f.riders.get(0).id(), Db.str(offer(id), "id"));
    var snapshot = tracking.snapshot(id, f.customer);
    assertNotNull(snapshot.get("eta_seconds"));
    assertEquals(true, snapshot.get("online"));
    var request =
        HttpRequest.newBuilder(
                URI.create("http://localhost:" + port + "/api/orders/" + id + "/track"))
            .header("Authorization", "Bearer " + tokens.issue(f.customer.id(), f.customer.role()))
            .GET()
            .build();
    var response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
    assertEquals(200, response.statusCode());
    var reader = new java.io.BufferedReader(new java.io.InputStreamReader(response.body()));
    assertTrue(readEvent(reader).contains("event:snapshot"));
    locations.ping(f.riders.get(0).id(), new Contracts.Point(12.973, 77.596));
    assertTrue(readEvent(reader).contains("event:location"));
    orders.transition(f.riders.get(0), id, "PICKED_UP");
    dispatch.publish();
    assertTrue(readEvent(reader).contains("PICKED_UP"));
    response.body().close();
    redis.template.delete("tomato:location:" + f.riders.get(0).id());
    assertNull(tracking.snapshot(id, f.customer).get("eta_seconds"));
  }

  String readEvent(java.io.BufferedReader reader) throws Exception {
    var pool = Executors.newSingleThreadExecutor();
    try {
      return pool.submit(
              () -> {
                StringBuilder b = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null && !line.isEmpty()) b.append(line);
                return b.toString();
              })
          .get(8, TimeUnit.SECONDS);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void supportGroundingClassificationOwnershipAndProviderFailure() {
    var f = fixture(1, 1);
    String id = create(f);
    var request = new Contracts.Ask(id, "Where is my order? Why is it late?");
    var answer = support.ask(f.customer, request);
    assertEquals("PAYMENT_PENDING", answer.get("delay_reason"));
    assertEquals("grounded_fallback", answer.get("mode"));
    assertEquals(List.of(), answer.get("tool_calls"));
    assertThrows(ApiException.class, () -> support.ask(f.stranger, request));
    pay(id, "paid", "250", 0);
    orders.transition(f.restaurant, id, "ACCEPTED");
    db.update(
        "UPDATE orders SET updated_at=(clock_timestamp() - INTERVAL '1 hour') WHERE id=?", id);
    assertEquals("PREPARATION_DELAY", support.ask(f.customer, request).get("delay_reason"));
    orders.transition(f.restaurant, id, "READY");
    assertEquals("UNKNOWN", support.ask(f.customer, request).get("delay_reason"));
    redis.template.delete("tomato:location:" + f.riders.get(0).id());
    assertEquals("UNAVAILABLE_RIDERS", support.ask(f.customer, request).get("delay_reason"));
    overrides.put("AI_API_KEY", "test");
    overrides.put("AI_BASE_URL", "http://localhost:1");
    assertEquals("grounded_fallback", support.ask(f.customer, request).get("mode"));
  }

  @Test
  void realAiToolProtocolAndInvalidFactsRejected() throws Exception {
    var f = fixture(0, 1);
    String id = create(f);
    var server =
        com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
    var count = new java.util.concurrent.atomic.AtomicInteger();
    var invalid = new java.util.concurrent.atomic.AtomicBoolean(false);
    server.createContext(
        "/v1/chat/completions",
        exchange -> {
          try {
            var req = json.readTree(exchange.getRequestBody());
            count.incrementAndGet();
            Object message;
            if (req.has("tools"))
              message =
                  Map.of(
                      "role",
                      "assistant",
                      "tool_calls",
                      List.of(
                          Map.of(
                              "id",
                              "call_1",
                              "type",
                              "function",
                              "function",
                              Map.of(
                                  "name",
                                  "get_order_context",
                                  "arguments",
                                  "{\"order_id\":\"" + id + "\"}"))));
            else {
              assertEquals("tool", req.path("messages").path(3).path("role").asText());
              message =
                  Map.of(
                      "role",
                      "assistant",
                      "content",
                      "{\"status\":\""
                          + (invalid.get() ? "DELIVERED" : "PLACED")
                          + "\",\"eta_seconds\":null,\"delay_reason\":\"PAYMENT_PENDING\"}");
            }
            byte[] bytes =
                json.writeValueAsBytes(Map.of("choices", List.of(Map.of("message", message))));
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
          } finally {
            exchange.close();
          }
        });
    server.start();
    try {
      overrides.put("AI_API_KEY", "protocol-test");
      overrides.put("AI_BASE_URL", "http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
      var ask = new Contracts.Ask(id, "Where?");
      assertEquals("ai_tool_call", support.ask(f.customer, ask).get("mode"));
      assertEquals(2, count.get());
      invalid.set(true);
      var fallback = support.ask(f.customer, ask);
      assertEquals("grounded_fallback", fallback.get("mode"));
      assertEquals("PLACED", fallback.get("status"));
    } finally {
      server.stop(0);
    }
  }

  @Test
  void batchingCompatibilitySurgeBoundsAndAtomicRateLimit() throws Exception {
    var f = fixture(1, 2);
    String first = ready(f), second = ready(f);
    dispatch.dispatch(first);
    dispatch.dispatch(second);
    assertEquals(2, db.count("SELECT reserved FROM riders"));
    var restaurant = db.one("SELECT * FROM restaurants WHERE id=?", f.restaurant.id());
    assertTrue(dispatch.radius(restaurant) >= 5 && dispatch.radius(restaurant) <= 10);
    orders.transition(f.customer, first, "CANCELLED");
    orders.transition(f.customer, second, "CANCELLED");
    var otherRestaurant = fixture(0, 1).restaurant;
    db.update("UPDATE restaurants SET lat=12.995 WHERE id=?", otherRestaurant.id());
    var bad =
        orders.create(
            f.customer,
            new Contracts.Create(
                otherRestaurant.id(), BigDecimal.TEN, 1, new Contracts.Point(13.1, 77.8)),
            Db.id());
    pay(bad.order().get("id").toString(), "ten", "10", 0);
    orders.transition(otherRestaurant, bad.order().get("id").toString(), "ACCEPTED");
    orders.transition(otherRestaurant, bad.order().get("id").toString(), "READY");
    String local = ready(f);
    dispatch.dispatch(local);
    dispatch.dispatch(bad.order().get("id").toString());
    assertEquals(1, db.count("SELECT reserved FROM riders"));
    overrides.put("RATE_LIMIT_ENABLED", true);
    overrides.put("RATE_LIMIT_API", 5);
    var responses =
        parallel(
            12,
            i -> {
              try {
                return request("GET", "/api/orders/" + local, f.customer, null, Map.of());
              } catch (Exception e) {
                throw new RuntimeException(e);
              }
            });
    assertEquals(
        5, responses.stream().filter(r -> ((HttpResponse<?>) r).statusCode() == 200).count());
    for (var r : responses)
      if (((HttpResponse<?>) r).statusCode() == 429)
        assertTrue(((HttpResponse<?>) r).headers().firstValue("Retry-After").isPresent());
  }

  @Test
  void capacityOneCompetingOrdersAndDuplicatePaymentConcurrency() throws Exception {
    var f = fixture(1, 1);
    List<String> ids = new ArrayList<>();
    for (int i = 0; i < 12; i++) ids.add(ready(f));
    parallel(
        12,
        i -> {
          dispatch.dispatch(ids.get(i));
          return true;
        });
    assertEquals(1, db.count("SELECT COUNT(*) FROM offers WHERE state='PENDING'"));
    String unpaid = create(f);
    var responses = parallel(12, i -> pay(unpaid, "one-event", "250", 0));
    assertEquals(
        1,
        responses.stream()
            .filter(x -> Boolean.FALSE.equals(((Map<?, ?>) x).get("duplicate")))
            .count());
    assertEquals(1, db.count("SELECT COUNT(*) FROM payments WHERE order_id=?", unpaid));
  }

  @Test
  void allOperationalDelayClassesUseLiveEvidence() {
    var f = fixture(1, 1);
    String id = ready(f);
    var ask = new Contracts.Ask(id, "Why late?");
    dispatch.dispatch(id);
    assertEquals("ON_TIME", support.ask(f.customer, ask).get("delay_reason"));
    var offer = offer(id);
    db.update("UPDATE offers SET expires_at=clock_timestamp() WHERE id=?", offer.get("id"));
    assertEquals("OFFER_TIMEOUT", support.ask(f.customer, ask).get("delay_reason"));
    dispatch.expire(Db.str(offer, "id"));
    db.update(
        "UPDATE offers SET created_at=(clock_timestamp() - INTERVAL '61 seconds') WHERE id=?",
        offer.get("id"));
    dispatch.dispatch(id);
    orders.accept(f.riders.get(0), f.riders.get(0).id(), Db.str(offer(id), "id"));
    redis.template.delete("tomato:location:" + f.riders.get(0).id());
    assertEquals("OFFLINE_RIDER", support.ask(f.customer, ask).get("delay_reason"));
    locations.ping(f.riders.get(0).id(), new Contracts.Point(12.9716, 77.5946));
    db.update(
        "UPDATE orders SET updated_at=(clock_timestamp() - INTERVAL '1 hour') WHERE id=?", id);
    assertEquals("PICKUP_DELAY", support.ask(f.customer, ask).get("delay_reason"));
    orders.transition(f.riders.get(0), id, "PICKED_UP");
    db.update(
        "UPDATE orders SET updated_at=(clock_timestamp() - INTERVAL '1 hour') WHERE id=?", id);
    assertEquals("DELIVERY_DELAY", support.ask(f.customer, ask).get("delay_reason"));
    orders.transition(f.riders.get(0), id, "DELIVERED");
    assertEquals("ON_TIME", support.ask(f.customer, ask).get("delay_reason"));
  }

  @Test
  void surgeChangesRadiusAndExpiredHeartbeatIsCleaned() throws Exception {
    var f = fixture(1, 1);
    var restaurant = db.one("SELECT * FROM restaurants WHERE id=?", f.restaurant.id());
    ready(f);
    assertEquals(5.0, dispatch.radius(restaurant));
    ready(f);
    ready(f);
    assertEquals(10.0, dispatch.radius(restaurant));
    overrides.put("SURGE_ENABLED", false);
    assertEquals(5.0, dispatch.radius(restaurant));
    String rider = f.riders.get(0).id();
    redis
        .template
        .opsForValue()
        .set(
            "tomato:location:" + rider,
            "12.9716,77.5946," + Instant.now().minusSeconds(61).toEpochMilli());
    redis
        .template
        .opsForZSet()
        .add("tomato:last_seen", rider, Instant.now().minusSeconds(61).toEpochMilli());
    assertNull(locations.get(rider));
    locations.cleanup();
    assertNull(redis.template.opsForZSet().score("tomato:geo", rider));
    locations.ping(rider, new Contracts.Point(12.9716, 77.5946));
    assertNotNull(locations.get(rider));
  }

  @Autowired org.springframework.security.oauth2.jwt.JwtEncoder encoder;

  @Test
  void expiredForgedAndWrongRoleJwtsAreRejected() throws Exception {
    var f = fixture(1, 1);
    String id = create(f);
    var claims =
        org.springframework.security.oauth2.jwt.JwtClaimsSet.builder()
            .issuer("tomato")
            .subject(f.customer.id())
            .claim("role", "CUSTOMER")
            .issuedAt(Instant.now().minusSeconds(120))
            .expiresAt(Instant.now().minusSeconds(60))
            .build();
    String token =
        encoder
            .encode(
                org.springframework.security.oauth2.jwt.JwtEncoderParameters.from(
                    org.springframework.security.oauth2.jwt.JwsHeader.with(
                            org.springframework.security.oauth2.jose.jws.MacAlgorithm.HS256)
                        .build(),
                    claims))
            .getTokenValue();
    assertEquals(
        401,
        request("GET", "/api/orders/" + id, null, null, Map.of("Authorization", "Bearer " + token))
            .statusCode());
    assertEquals(
        401,
        request(
                "GET",
                "/api/orders/" + id,
                null,
                null,
                Map.of(
                    "Authorization",
                    "Bearer " + token.substring(0, token.length() - 8) + "forgedxx"))
            .statusCode());
    assertEquals(
        401,
        request(
                "GET",
                "/api/orders/" + id,
                new Actor(f.customer.id(), "ADMIN", Instant.now().plusSeconds(60)),
                null,
                Map.of())
            .statusCode());
    var noExpiry =
        org.springframework.security.oauth2.jwt.JwtClaimsSet.builder()
            .issuer("tomato")
            .subject(f.customer.id())
            .claim("role", "CUSTOMER")
            .issuedAt(Instant.now())
            .build();
    String immortal =
        encoder
            .encode(
                org.springframework.security.oauth2.jwt.JwtEncoderParameters.from(
                    org.springframework.security.oauth2.jwt.JwsHeader.with(
                            org.springframework.security.oauth2.jose.jws.MacAlgorithm.HS256)
                        .build(),
                    noExpiry))
            .getTokenValue();
    assertEquals(
        401,
        request(
                "GET",
                "/api/orders/" + id,
                null,
                null,
                Map.of("Authorization", "Bearer " + immortal))
            .statusCode());
  }

  @Test
  void webhookUsesOriginalUtf8BytesOverHttp() throws Exception {
    var f = fixture(0, 1);
    String id = create(f);
    String raw =
        "{ \"id\": \"utf8-event\", \"type\": \"payment.succeeded\", \"note\": \"café\", \"data\":"
            + " {\"order_id\":\""
            + id
            + "\",\"amount\":250}}";
    assertEquals(
        200,
        request(
                "POST",
                "/api/payments/webhook",
                null,
                raw,
                Map.of("X-Signature", signature(raw, Instant.now().getEpochSecond())))
            .statusCode());
  }

  @Test
  void oversizedChunkedBodiesAreRejected() throws Exception {
    var f = fixture(0, 1);
    byte[] content =
        ("{\"question\":\"" + "a".repeat(66000) + "\"}")
            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
    var r =
        http.send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/support/ask"))
                .header("Authorization", "Bearer " + tokens.issue(f.customer.id(), "CUSTOMER"))
                .header("Content-Type", "application/json")
                .POST(
                    HttpRequest.BodyPublishers.ofInputStream(
                        () -> new java.io.ByteArrayInputStream(content)))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(413, r.statusCode());
  }

  @Test
  void registrationLoginDuplicateAndEscalation() throws Exception {
    String email = "Customer@example.test", password = "correct-passphrase-123";
    var created =
        request(
            "POST",
            "/api/auth/register",
            null,
            Map.of("email", email, "password", password),
            Map.of());
    assertEquals(201, created.statusCode(), created.body());
    var result = json.readTree(created.body());
    assertEquals("CUSTOMER", result.path("role").asText());
    assertFalse(result.path("token").asText().isBlank());
    assertEquals(86400, result.path("expires_in").asInt());
    var stored = db.one("SELECT * FROM users WHERE lower(email)=?", Accounts.normalize(email));
    assertTrue(stored.get("password_hash").toString().startsWith("$2a$12$"));
    assertFalse(stored.get("password_hash").equals(password));
    assertEquals(
        200,
        request(
                "POST",
                "/api/auth/login",
                null,
                Map.of("email", email.toLowerCase(Locale.ROOT), "password", password),
                Map.of())
            .statusCode());
    assertEquals(
        401,
        request(
                "POST",
                "/api/auth/login",
                null,
                Map.of("email", email, "password", "wrong-passphrase"),
                Map.of())
            .statusCode());
    assertEquals(
        401,
        request(
                "POST",
                "/api/auth/login",
                null,
                Map.of("email", "absent@example.test", "password", password),
                Map.of())
            .statusCode());
    assertEquals(
        409,
        request(
                "POST",
                "/api/auth/register",
                null,
                Map.of("email", email.toLowerCase(Locale.ROOT), "password", password),
                Map.of())
            .statusCode());
    for (String role : List.of("ADMIN", "RIDER", "RESTAURANT"))
      assertEquals(
          403,
          request(
                  "POST",
                  "/api/auth/register",
                  null,
                  Map.of("email", "attacker@example.test", "password", password, "role", role),
                  Map.of())
              .statusCode());
    assertEquals(
        422,
        request(
                "POST",
                "/api/auth/register",
                null,
                Map.of("email", "invalid", "password", "short"),
                Map.of())
            .statusCode());
  }

  @Test
  void adminBootstrapIsExplicitIdempotentAndCannotUpgradeCustomers() {
    accounts.bootstrap();
    assertEquals(0, db.count("SELECT COUNT(*) FROM users WHERE role='ADMIN'"));
    overrides.put("ADMIN_BOOTSTRAP_ENABLED", true);
    overrides.put("ADMIN_EMAIL", "admin@example.test");
    overrides.put("ADMIN_PASSWORD", "admin-test-passphrase");
    accounts.bootstrap();
    accounts.bootstrap();
    assertEquals(1, db.count("SELECT COUNT(*) FROM users WHERE role='ADMIN'"));
    assertEquals(
        "ADMIN",
        accounts.login(new Accounts.Login("admin@example.test", "admin-test-passphrase")).role());
    accounts.register(new Accounts.Register("customer@example.test", "customer-passphrase", null));
    overrides.put("ADMIN_EMAIL", "customer@example.test");
    assertThrows(IllegalStateException.class, () -> accounts.bootstrap());
    assertEquals(
        "CUSTOMER",
        db.one("SELECT role FROM users WHERE email='customer@example.test'").get("role"));
  }

  @Test
  void boundedAdminDelaysAndPagination() throws Exception {
    var f = fixture(1, 1);
    for (int i = 0; i < 5; i++) create(f);
    String ready = ready(f);
    String admin = Db.id();
    db.update("INSERT INTO users(id,role) VALUES(?,'ADMIN')", admin);
    Actor actor = new Actor(admin, "ADMIN", Instant.now().plusSeconds(600));
    assertEquals(401, request("GET", "/api/ops/delays", null, null, Map.of()).statusCode());
    assertEquals(403, request("GET", "/api/ops/delays", f.customer, null, Map.of()).statusCode());
    String cursor = "";
    int count = 0;
    boolean more = true;
    while (more) {
      var r = request("GET", "/api/ops/delays?limit=2&cursor=" + cursor, actor, null, Map.of());
      assertEquals(200, r.statusCode(), r.body());
      var page = json.readTree(r.body());
      assertTrue(page.path("orders").size() <= 2);
      for (var row : page.path("orders")) {
        assertEquals("PAYMENT_PENDING", row.path("delay_reason").asText());
        assertTrue(row.has("updated_at"));
        assertNotEquals(ready, row.path("id").asText());
        count++;
      }
      cursor = page.path("next_cursor").asText();
      more = page.path("has_more").asBoolean();
    }
    assertEquals(5, count);
    assertEquals(
        422, request("GET", "/api/ops/delays?limit=101", actor, null, Map.of()).statusCode());
  }

  @Test
  void httpErrorsAndOpenApiSchemas() throws Exception {
    var f = fixture(0, 1);
    String id = create(f);
    var unsupported =
        request(
            "POST",
            "/api/orders",
            f.customer,
            "{}",
            Map.of("Content-Type", "text/plain", "Idempotency-Key", "content-type"));
    assertEquals(415, unsupported.statusCode(), unsupported.body());
    assertEquals(
        "UNSUPPORTED_MEDIA_TYPE",
        json.readTree(unsupported.body()).path("error").path("code").asText());
    assertEquals(
        400,
        request("POST", "/api/orders", f.customer, "{", Map.of("Idempotency-Key", "malformed"))
            .statusCode());
    assertEquals(
        422,
        request("POST", "/api/orders", f.customer, Map.of(), Map.of("Idempotency-Key", "invalid"))
            .statusCode());
    assertEquals(
        409,
        request(
                "POST",
                "/api/orders/" + id + "/status",
                f.restaurant,
                Map.of("status", "READY"),
                Map.of())
            .statusCode());
    var spec = json.readTree(request("GET", "/v3/api-docs", null, null, Map.of()).body());
    var schemas = spec.path("components").path("schemas");
    assertTrue(schemas.path("Webhook").path("properties").has("data"));
    assertTrue(schemas.path("PaymentData").path("properties").has("order_id"));
    assertTrue(schemas.path("Offer").path("properties").has("offer_id"));
    assertTrue(schemas.path("EvalResult").path("properties").has("riders"));
    assertTrue(
        spec.path("paths")
            .path("/api/orders/{id}/track")
            .path("get")
            .path("responses")
            .path("200")
            .path("content")
            .has("text/event-stream"));
    assertEquals(
        0, spec.path("paths").path("/api/auth/login").path("post").path("security").size());
  }

  @Test
  void locationIngestionOneFreshQueryAndNoSqlWrites() throws Exception {
    var f = fixture(1, 1);
    var rider = f.riders.get(0);
    org.mockito.Mockito.clearInvocations(querySpy);
    assertEquals(
        200,
        request(
                "POST",
                "/api/riders/" + rider.id() + "/location",
                rider,
                Map.of("lat", 12.97, "lng", 77.59),
                Map.of())
            .statusCode());
    var calls = org.mockito.Mockito.mockingDetails(querySpy).getInvocations();
    assertEquals(
        1, calls.stream().filter(i -> i.getMethod().getName().equals("queryForList")).count());
    assertEquals(0, calls.stream().filter(i -> i.getMethod().getName().equals("update")).count());
    db.update("UPDATE users SET role='CUSTOMER' WHERE id=?", rider.id());
    assertEquals(
        401,
        request(
                "POST",
                "/api/riders/" + rider.id() + "/location",
                rider,
                Map.of("lat", 12.97, "lng", 77.59),
                Map.of())
            .statusCode());
  }

  @Test
  void readinessProbeDoesNotConsumeRedisCommands() throws Exception {
    long before = redisPingCalls();
    var response = request("GET", "/actuator/health/readiness", null, null, Map.of());
    assertEquals(200, response.statusCode());
    assertTrue(response.body().contains("UP"));
    assertEquals(before, redisPingCalls());
  }

  long redisPingCalls() {
    try (var connection = redis.template.getConnectionFactory().getConnection()) {
      String stats =
          connection.serverCommands().info("commandstats").getProperty("cmdstat_ping", "calls=0");
      return Long.parseLong(stats.substring("calls=".length()).split(",")[0]);
    }
  }

  @Test
  void idleStreamPollingIsBoundedAndOutboxWakesItImmediately() {
    overrides.put("STREAM_IDLE_POLL_MS", "30000");
    dispatch.ensureGroup();
    long before = streamReadCalls();
    for (int i = 0; i < 20; i++) dispatch.pollStream();
    assertEquals(1, streamReadCalls() - before);
    assertTrue(dispatch.nextStreamPollNanos - System.nanoTime() > 0);
    var f = fixture(1, 1);
    String id = ready(f);
    dispatch.publish();
    assertEquals(0, dispatch.nextStreamPollNanos);
    dispatch.pollStream();
    assertEquals(
        1, db.count("SELECT COUNT(*) FROM offers WHERE order_id=? AND state='PENDING'", id));
    assertEquals(0, dispatch.nextStreamPollNanos);
    assertEquals(2, streamReadCalls() - before);
  }

  long streamReadCalls() {
    try (var connection = redis.template.getConnectionFactory().getConnection()) {
      String stats =
          connection
              .serverCommands()
              .info("commandstats")
              .getProperty("cmdstat_xreadgroup", "calls=0");
      return Long.parseLong(stats.substring("calls=".length()).split(",")[0]);
    }
  }

  @Test
  void retriesDoNotFloodStreamsAndCapacityRestorationProgresses() {
    var f = fixture(0, 2);
    List<String> ids = new ArrayList<>();
    for (int i = 0; i < 10; i++) ids.add(ready(f));
    dispatch.publish();
    dispatch.consume();
    long messages = db.count("SELECT COUNT(*) FROM outbox_events WHERE kind='DISPATCH'");
    for (int i = 0; i < 20; i++) {
      db.update("UPDATE orders SET next_dispatch_at=clock_timestamp() WHERE status='READY'");
      dispatch.maintenance();
      dispatch.publish();
      dispatch.consume();
    }
    assertEquals(10, messages);
    assertEquals(messages, db.count("SELECT COUNT(*) FROM outbox_events WHERE kind='DISPATCH'"));
    var riders = fixture(5, 2).riders;
    db.update("UPDATE orders SET next_dispatch_at=clock_timestamp() WHERE status='READY'");
    dispatch.maintenance();
    assertEquals(10, db.count("SELECT COUNT(*) FROM offers WHERE state='PENDING'"));
    for (var offer : db.list("SELECT * FROM offers WHERE state='PENDING'")) {
      Actor rider =
          riders.stream()
              .filter(r -> r.id().equals(offer.get("rider_id")))
              .findFirst()
              .orElseThrow();
      orders.accept(rider, rider.id(), Db.str(offer, "id"));
      orders.transition(rider, Db.str(offer, "order_id"), "PICKED_UP");
      orders.transition(rider, Db.str(offer, "order_id"), "DELIVERED");
    }
    assertEquals(10, db.count("SELECT COUNT(*) FROM orders WHERE status='DELIVERED'"));
    assertEquals(0, db.count("SELECT SUM(reserved+active) FROM riders"));
    assertInvariants();
  }

  @Test
  void supportAnswerContainsOnlyActualLatestRiderLocation() {
    var f = fixture(1, 1);
    String id = ready(f);
    dispatch.dispatch(id);
    orders.accept(f.riders.get(0), f.riders.get(0).id(), Db.str(offer(id), "id"));
    locations.ping(f.riders.get(0).id(), new Contracts.Point(12.9731, 77.5962));
    var result = support.ask(f.customer, new Contracts.Ask(id, "Where is my order?"));
    assertTrue(result.get("answer").toString().contains("12.9731"));
    assertTrue(result.get("answer").toString().contains("77.5962"));
    assertEquals("READY", result.get("status"));
    assertNotNull(result.get("eta_seconds"));
  }

  @Test
  void surgeUsesTwoQueriesRegardlessOfRiderCountAndBatchLocationsStayFresh() {
    var f = fixture(100, 1);
    var restaurant = db.one("SELECT * FROM restaurants WHERE id=?", f.restaurant.id());
    org.mockito.Mockito.clearInvocations(querySpy);
    dispatch.radius(restaurant);
    long queries =
        org.mockito.Mockito.mockingDetails(querySpy).getInvocations().stream()
            .filter(
                i ->
                    i.getMethod().getName().equals("queryForObject")
                        && i.getMethod().getParameterTypes()[1] == Class.class)
            .count();
    assertEquals(2, queries, "One aggregated capacity query and one local demand query");
    String old = f.riders.get(0).id();
    redis
        .template
        .opsForValue()
        .set(
            "tomato:location:" + old,
            "12.9716,77.5946," + Instant.now().minusSeconds(61).toEpochMilli());
    assertEquals(99, locations.nearest(12.9716, 77.5946, 5).size());
  }

  @Test
  void postgresClockExpirySurvivesWaitingForOrderLock() throws Exception {
    var f = fixture(1, 1);
    String id = ready(f);
    dispatch.dispatch(id);
    var offer = offer(id);
    db.update(
        "UPDATE offers SET expires_at=clock_timestamp()+INTERVAL '2 seconds' WHERE id=?",
        offer.get("id"));
    var locked = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var executor = Executors.newFixedThreadPool(2);
    try {
      var holder =
          executor.submit(
              () ->
                  db.transaction(
                      () -> {
                        db.order(id, true);
                        locked.countDown();
                        try {
                          release.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                          throw new RuntimeException(e);
                        }
                        return null;
                      }));
      assertTrue(locked.await(5, TimeUnit.SECONDS));
      var accept =
          executor.submit(
              () -> orders.accept(f.riders.get(0), f.riders.get(0).id(), Db.str(offer, "id")));
      Thread.sleep(2200);
      assertFalse(accept.isDone(), "Acceptance must wait for the real row lock");
      release.countDown();
      holder.get(5, TimeUnit.SECONDS);
      var failure = assertThrows(ExecutionException.class, () -> accept.get(5, TimeUnit.SECONDS));
      assertInstanceOf(ApiException.class, failure.getCause());
      assertEquals(0, db.count("SELECT COUNT(*) FROM assignments"));
    } finally {
      release.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  void postgresSchemaConstraintsIsolationUtcAndSkipLocked() throws Exception {
    var f = fixture(1, 1);
    String id = ready(f);
    assertEquals(
        "read committed", db.one("SHOW transaction_isolation").get("transaction_isolation"));
    assertEquals("UTC", db.one("SHOW TIME ZONE").get("TimeZone"));
    assertThrows(
        org.springframework.dao.DataIntegrityViolationException.class,
        () -> db.update("UPDATE orders SET customer_id='missing' WHERE id=?", id));
    db.update(
        "INSERT INTO assignments(order_id,rider_id,units) VALUES(?,?,1)", id, f.riders.get(0).id());
    assertThrows(
        org.springframework.dao.DuplicateKeyException.class,
        () ->
            db.update(
                "INSERT INTO assignments(order_id,rider_id,units) VALUES(?,?,1)",
                id,
                f.riders.get(0).id()));
    db.update("DELETE FROM assignments WHERE order_id=?", id);
    try (var first = db.sql.getDataSource().getConnection();
        var second = db.sql.getDataSource().getConnection()) {
      first.setAutoCommit(false);
      second.setAutoCommit(false);
      try (var a = first.prepareStatement("SELECT id FROM orders WHERE id=? FOR NO KEY UPDATE");
          var b =
              second.prepareStatement("SELECT id FROM orders WHERE id=? FOR UPDATE SKIP LOCKED")) {
        a.setString(1, id);
        b.setString(1, id);
        b.setQueryTimeout(3);
        try (var r = a.executeQuery()) {
          assertTrue(r.next());
        }
        try (var r = b.executeQuery()) {
          assertFalse(r.next());
        }
      } finally {
        first.rollback();
        second.rollback();
      }
    }
    db.update("INSERT INTO users(id,role,email) VALUES(?,'CUSTOMER','Case@example.test')", Db.id());
    assertThrows(
        org.springframework.dao.DuplicateKeyException.class,
        () ->
            db.update(
                "INSERT INTO users(id,role,email) VALUES(?,'CUSTOMER','case@example.test')",
                Db.id()));
  }

  @Test
  void publicLandingExposesOnlyDocumentationAndHealth() throws Exception {
    var response = request("GET", "/", null, null, Map.of());
    assertEquals(200, response.statusCode());
    assertTrue(response.body().contains("href=\"/docs\""));
    assertTrue(response.body().contains("href=\"/actuator/health\""));
    assertEquals(401, request("GET", "/api/orders/" + Db.id(), null, null, Map.of()).statusCode());
  }

  @Test
  void batchedEvaluationPreservesCoordinatesHeartbeatTtlAndPasswordIsolation() {
    var f = fixture(10, 2);
    for (var rider : f.riders) {
      var position = locations.get(rider.id());
      assertEquals(12.9716, position.get("lat"));
      assertEquals(77.5946, position.get("lng"));
      long ttl = redis.template.getExpire("tomato:location:" + rider.id());
      assertTrue(ttl > 50 && ttl <= 60);
      assertNull(
          db.one("SELECT password_hash FROM users WHERE id=?", rider.id()).get("password_hash"));
    }
    assertEquals(10, locations.nearest(12.9716, 77.5946, 5).size());
    locations.pingBatch(List.of(f.riders.get(0).id()), new Contracts.Point(89.0, 1.0));
    assertEquals(89.0, locations.get(f.riders.get(0).id()).get("lat"));
    assertTrue(accounts.passwords.encode("UnchangedStrength123!").startsWith("$2a$12$"));
  }

  @Test
  void outboxBatchIsDurableAndOnlyCommittedEventsWakeIdlePublisher() {
    var f = fixture(1, 1);
    String id = create(f);
    dispatch.publish();
    long sleeping = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
    dispatch.nextOutboxPollNanos = sleeping;
    assertThrows(
        IllegalStateException.class,
        () ->
            db.transaction(
                () -> {
                  db.event(id, "TRACK");
                  throw new IllegalStateException("rollback");
                }));
    assertEquals(sleeping, dispatch.nextOutboxPollNanos);
    db.transaction(
        () -> {
          for (int n = 0; n < 75; n++) db.event(id, "TRACK");
          return null;
        });
    assertEquals(0, dispatch.nextOutboxPollNanos);
    dispatch.publish();
    assertEquals(0, db.count("SELECT COUNT(*) FROM outbox_events WHERE published=FALSE"));
    dispatch.nextOutboxPollNanos = 0;
    overrides.put("OUTBOX_IDLE_POLL_MS", "1000");
    overrides.put("WORKERS_ENABLED", "true");
    org.mockito.Mockito.clearInvocations(querySpy);
    for (int n = 0; n < 10; n++) dispatch.scheduledPublish();
    long queries =
        org.mockito.Mockito.mockingDetails(querySpy).getInvocations().stream()
            .filter(call -> call.getMethod().getName().equals("queryForList"))
            .count();
    assertEquals(1, queries);
  }
}
