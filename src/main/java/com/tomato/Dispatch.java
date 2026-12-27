package com.tomato;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
class Dispatch {
  final Db db;
  final Redis redis;
  final Locations locations;
  final Settings settings;
  final MeterRegistry metrics;
  final String consumer = Db.id();
  volatile boolean groupReady = false;
  volatile long nextStreamPollNanos;
  volatile long nextOutboxPollNanos;
  String claimCursor = "0-0";
  static final String STREAM = "tomato:dispatch", GROUP = "dispatchers";

  Dispatch(Db db, Redis redis, Locations locations, Settings settings, MeterRegistry metrics) {
    this.db = db;
    this.redis = redis;
    this.locations = locations;
    this.settings = settings;
    this.metrics = metrics;
  }

  boolean enabled() {
    return settings.flag("WORKERS_ENABLED", true);
  }

  void dispatch(String id) {
    db.transaction(
        () -> {
          var o = db.order(id, true);
          if (!"READY".equals(o.get("status"))
              || o.get("rider_id") != null
              || db.count("SELECT COUNT(*) FROM offers WHERE order_id=? AND state='PENDING'", id)
                  > 0) return null;
          var restaurant = db.one("SELECT * FROM restaurants WHERE id=?", o.get("restaurant_id"));
          double radius = radius(restaurant);
          var candidates =
              locations.nearest(
                  ((Number) restaurant.get("lat")).doubleValue(),
                  ((Number) restaurant.get("lng")).doubleValue(),
                  radius);
          for (String rider : candidates) {
            var position = locations.get(rider);
            if (position == null || Tracking.distance(position, restaurant) > radius) continue;
            if (db.count(
                    "SELECT COUNT(*) FROM offers WHERE order_id=? AND rider_id=? AND"
                        + " created_at>(clock_timestamp() - INTERVAL '60 seconds')",
                    id,
                    rider)
                > 0) continue;
            var r = db.one("SELECT * FROM riders WHERE id=? FOR NO KEY UPDATE", rider);
            if (Db.num(r, "reserved") + Db.num(r, "active") + Db.num(o, "units")
                > Db.num(r, "capacity")) continue;
            if (!compatible(o, restaurant, rider)) continue;
            int units = Db.num(o, "units");
            String offer = Db.id();
            if (db.update(
                    "UPDATE riders SET reserved=reserved+? WHERE id=? AND"
                        + " reserved+active+?<=capacity",
                    units,
                    rider,
                    units)
                != 1) continue;
            db.update(
                "INSERT INTO offers(id,order_id,rider_id,units,expires_at)"
                    + " VALUES(?,?,?,?,(clock_timestamp() + ? * INTERVAL '1 second'))",
                offer,
                id,
                rider,
                units,
                settings.number("OFFER_TIMEOUT_SECONDS", 30));
            db.event(id, "TRACK");
            metrics.counter("tomato.dispatch.offers").increment();
            metrics
                .timer("tomato.dispatch.latency")
                .record(
                    java.time.Duration.between(Db.instant(o.get("updated_at")), Instant.now())
                        .abs());
            return null;
          }
          db.update(
              "UPDATE orders SET next_dispatch_at=(clock_timestamp() + INTERVAL '2 seconds') WHERE"
                  + " id=?",
              id);
          metrics.counter("tomato.dispatch.no_capacity").increment();
          return null;
        });
  }

  double radius(Map<String, Object> restaurant) {
    double base = settings.decimal("DISPATCH_RADIUS_KM", 5),
        max = settings.decimal("DISPATCH_MAX_RADIUS_KM", 10);
    if (!settings.flag("SURGE_ENABLED", true)) return base;
    double lat = ((Number) restaurant.get("lat")).doubleValue(),
        lng = ((Number) restaurant.get("lng")).doubleValue();
    var ids = locations.nearest(lat, lng, base);
    long capacity =
        ids.isEmpty()
            ? 0
            : db.count(
                "SELECT COALESCE(SUM(capacity-reserved-active),0) FROM riders WHERE id IN ("
                    + String.join(",", Collections.nCopies(ids.size(), "?"))
                    + ")",
                ids.toArray());
    double delta = base / 111;
    long demand =
        db.count(
            "SELECT COUNT(*) FROM orders o JOIN restaurants r ON r.id=o.restaurant_id WHERE"
                + " o.status='READY' AND o.rider_id IS NULL AND r.lat BETWEEN ? AND ? AND r.lng"
                + " BETWEEN ? AND ?",
            lat - delta,
            lat + delta,
            lng - delta / Math.max(.01, Math.cos(Math.toRadians(lat))),
            lng + delta / Math.max(.01, Math.cos(Math.toRadians(lat))));
    double multiplier = Math.max(1, Math.min(2, demand / (double) Math.max(1, capacity)));
    double result = Math.min(max, base * multiplier);
    metrics.summary("tomato.dispatch.radius_km").record(result);
    return result;
  }

  boolean hasEligibleRider(Map<String, Object> order) {
    var restaurant = db.one("SELECT * FROM restaurants WHERE id=?", order.get("restaurant_id"));
    double radius = radius(restaurant);
    for (String rider :
        locations.nearest(
            ((Number) restaurant.get("lat")).doubleValue(),
            ((Number) restaurant.get("lng")).doubleValue(),
            radius)) {
      var position = locations.get(rider);
      if (position == null || Tracking.distance(position, restaurant) > radius) continue;
      if (db.count(
              "SELECT COUNT(*) FROM riders WHERE id=? AND capacity-reserved-active>=?",
              rider,
              order.get("units"))
          == 0) continue;
      if (db.count(
              "SELECT COUNT(*) FROM offers WHERE order_id=? AND rider_id=? AND"
                  + " created_at>(clock_timestamp() - INTERVAL '60 seconds')",
              order.get("id"),
              rider)
          > 0) continue;
      if (compatible(order, restaurant, rider)) return true;
    }
    return false;
  }

  boolean compatible(Map<String, Object> order, Map<String, Object> restaurant, String rider) {
    var stops =
        db.list(
            "SELECT o.*,r.lat AS pickup_lat,r.lng AS pickup_lng FROM orders o JOIN restaurants r ON"
                + " r.id=o.restaurant_id WHERE o.id<>? AND (o.rider_id=? AND o.status IN"
                + " ('READY','PICKED_UP') OR EXISTS(SELECT 1 FROM offers f WHERE f.order_id=o.id"
                + " AND f.rider_id=? AND f.state='PENDING'))",
            order.get("id"),
            rider,
            rider);
    if (stops.isEmpty()) return true;
    if (!settings.flag("BATCHING_ENABLED", true) || stops.size() >= 2) return false;
    var other = stops.get(0);
    var pickup =
        Map.<String, Object>of("lat", other.get("pickup_lat"), "lng", other.get("pickup_lng"));
    if ("PICKED_UP".equals(other.get("status"))) return false;
    if (Tracking.distance(restaurant, pickup) > settings.decimal("BATCH_PICKUP_KM", 1))
      return false;
    double original = Tracking.distance(restaurant, order) + Tracking.distance(pickup, other);
    double route =
        Tracking.distance(restaurant, pickup)
            + Math.min(
                Tracking.distance(pickup, order) + Tracking.distance(order, other),
                Tracking.distance(pickup, other) + Tracking.distance(other, order));
    double detour =
        Math.max(
            0,
            route
                - Math.max(Tracking.distance(restaurant, order), Tracking.distance(pickup, other)));
    return detour <= settings.decimal("BATCH_MAX_DETOUR_KM", 2)
        && route <= Math.max(.5, original) * settings.decimal("BATCH_MAX_ROUTE_RATIO", 1.5);
  }

  void expire(String offerId) {
    var prior = db.one("SELECT order_id,rider_id FROM offers WHERE id=?", offerId);
    db.transaction(
        () -> {
          var o = db.order(Db.str(prior, "order_id"), true);
          db.one("SELECT id FROM riders WHERE id=? FOR NO KEY UPDATE", prior.get("rider_id"));
          var offer = db.one("SELECT * FROM offers WHERE id=? FOR NO KEY UPDATE", offerId);
          if (db.update(
                  "UPDATE offers SET state='EXPIRED' WHERE id=? AND state='PENDING' AND"
                      + " expires_at<=clock_timestamp()",
                  offerId)
              == 1) {
            db.update(
                "UPDATE riders SET reserved=reserved-? WHERE id=?",
                offer.get("units"),
                offer.get("rider_id"));
            if ("READY".equals(o.get("status")) && o.get("rider_id") == null) {
              db.update(
                  "UPDATE orders SET next_dispatch_at=clock_timestamp() WHERE id=?", o.get("id"));
              db.event(Db.str(o, "id"), "DISPATCH");
            }
            db.event(Db.str(o, "id"), "TRACK");
            metrics.counter("tomato.dispatch.expired").increment();
          }
          return null;
        });
  }

  @Scheduled(fixedDelay = 500)
  void scheduledMaintenance() {
    if (enabled()) maintenance();
  }

  void maintenance() {
    safe(
        "maintenance",
        () -> {
          for (var row :
              db.list(
                  "SELECT id FROM offers WHERE state='PENDING' AND expires_at<=clock_timestamp()"
                      + " LIMIT 200")) expire(Db.str(row, "id"));
          for (var row :
              db.list(
                  "SELECT id FROM orders WHERE status='READY' AND rider_id IS NULL AND"
                      + " next_dispatch_at<=clock_timestamp() AND NOT EXISTS(SELECT 1 FROM"
                      + " offers f WHERE f.order_id=orders.id AND f.state='PENDING') ORDER BY"
                      + " created_at LIMIT 200")) dispatch(Db.str(row, "id"));
        });
  }

  @Scheduled(fixedDelay = 100)
  void scheduledPublish() {
    if (!enabled()) return;
    long now = System.nanoTime();
    if (nextOutboxPollNanos != 0 && now - nextOutboxPollNanos < 0) return;
    // Set before querying: a concurrent commit must be able to wake the next poll.
    nextOutboxPollNanos =
        now
            + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(
                Math.max(100, Math.min(2000, settings.number("OUTBOX_IDLE_POLL_MS", 100))));
    publish();
  }

  @org.springframework.transaction.event.TransactionalEventListener
  void outboxCommitted(OutboxReady event) {
    nextOutboxPollNanos = 0;
  }

  void publish() {
    safe(
        "outbox",
        () -> {
          for (int n = 0; n < 4; n++) {
            Boolean found =
                db.transaction(
                    () -> {
                      var rows =
                          db.list(
                              "SELECT * FROM outbox_events WHERE published=FALSE ORDER BY id LIMIT"
                                  + " 50 FOR UPDATE SKIP LOCKED");
                      if (rows.isEmpty()) return false;
                      for (var event : rows) {
                        String order = Db.str(event, "order_id");
                        if ("DISPATCH".equals(event.get("kind"))) {
                          redis.command("XADD", STREAM, "*", "order_id", order);
                          // Wake this instance immediately; PostgreSQL maintenance also reconciles
                          // READY.
                          nextStreamPollNanos = 0;
                        } else redis.template.convertAndSend("tomato:tracking", order);
                      }
                      db.update(
                          "UPDATE outbox_events SET published=TRUE WHERE id IN ("
                              + String.join(",", Collections.nCopies(rows.size(), "?"))
                              + ")",
                          rows.stream().map(row -> row.get("id")).toArray());
                      return rows.size() == 50;
                    });
            if (!found) break;
            // Full batches imply possible backlog: retain the active 100 ms cadence.
            nextOutboxPollNanos = 0;
          }
        });
  }

  synchronized void ensureGroup() {
    if (groupReady) return;
    try {
      redis.command("XGROUP", "CREATE", STREAM, GROUP, "0", "MKSTREAM");
    } catch (RuntimeException e) {
      if (!Objects.toString(
              org.springframework.core.NestedExceptionUtils.getMostSpecificCause(e).getMessage(),
              "")
          .contains("BUSYGROUP")) throw e;
    }
    groupReady = true;
  }

  @Scheduled(fixedDelay = 100)
  void scheduledConsume() {
    if (enabled()) pollStream();
  }

  void pollStream() {
    long now = System.nanoTime();
    if (nextStreamPollNanos != 0 && now - nextStreamPollNanos < 0) return;
    // Set the deadline before reading, so a concurrent publisher's wakeup cannot be lost.
    int idleMillis = Math.max(100, Math.min(30000, settings.number("STREAM_IDLE_POLL_MS", 100)));
    nextStreamPollNanos = now + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(idleMillis);
    consume();
  }

  void consume() {
    safe(
        "consume",
        () -> {
          ensureGroup();
          var records =
              redis
                  .template
                  .opsForStream()
                  .read(
                      org.springframework.data.redis.connection.stream.Consumer.from(
                          GROUP, consumer),
                      org.springframework.data.redis.connection.stream.StreamReadOptions.empty()
                          .count(100),
                      org.springframework.data.redis.connection.stream.StreamOffset.create(
                          STREAM,
                          org.springframework.data.redis.connection.stream.ReadOffset
                              .lastConsumed()));
          if (records != null && !records.isEmpty()) {
            nextStreamPollNanos = 0;
            for (var record : records) {
              Object order = record.getValue().get("order_id");
              if (order == null) throw new IllegalStateException("Missing stream order_id");
              dispatch(order.toString());
              redis.template.opsForStream().acknowledge(STREAM, GROUP, record.getId());
              redis.template.opsForStream().delete(STREAM, record.getId());
            }
          }
        });
  }

  @Scheduled(fixedDelayString = "${DISPATCH_RECOVERY_INTERVAL_MS:2000}")
  void scheduledRecover() {
    if (enabled()) recover();
  }

  void recover() {
    safe(
        "recover",
        () -> {
          ensureGroup();
          var result =
              Redis.array(
                  redis.command(
                      "XAUTOCLAIM", STREAM, GROUP, consumer, "10000", claimCursor, "COUNT", "100"));
          if (result.size() > 1) {
            claimCursor = Redis.text(result.get(0));
            process(Redis.array(result.get(1)));
          }
        });
  }

  void process(List<?> records) {
    for (Object record : records) {
      var pair = Redis.array(record);
      if (pair.size() < 2) continue;
      var fields = Redis.array(pair.get(1));
      String order = null;
      for (int i = 0; i + 1 < fields.size(); i += 2)
        if ("order_id".equals(Redis.text(fields.get(i)))) order = Redis.text(fields.get(i + 1));
      if (order == null) throw new IllegalStateException("Missing stream order_id");
      dispatch(order);
      redis.command("XACK", STREAM, GROUP, Redis.text(pair.get(0)));
      redis.command("XDEL", STREAM, Redis.text(pair.get(0)));
    }
  }

  void safe(String job, Runnable task) {
    try {
      db.performance.measure(
          "worker." + job,
          () -> {
            task.run();
            return null;
          });
    } catch (RuntimeException e) {
      groupReady = false;
      metrics.counter("tomato.worker.failures", "job", job).increment();
      org.slf4j.LoggerFactory.getLogger(Dispatch.class)
          .warn(
              "worker_failed job={} type={} message={}",
              job,
              e.getClass().getSimpleName(),
              org.springframework.core.NestedExceptionUtils.getMostSpecificCause(e).getMessage());
    }
  }
}
