package com.tomato;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.context.annotation.*;
import org.springframework.data.redis.listener.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Service
class Tracking {
  final Db db;
  final Locations locations;
  final Settings settings;

  record Subscription(String order, Actor actor, SseEmitter emitter) {}

  final Set<Subscription> subscribers = ConcurrentHashMap.newKeySet();

  Tracking(Db db, Locations locations, Settings settings) {
    this.db = db;
    this.locations = locations;
    this.settings = settings;
  }

  static double distance(double lat1, double lng1, double lat2, double lng2) {
    double a = Math.toRadians(lat2 - lat1), b = Math.toRadians(lng2 - lng1);
    double h =
        Math.pow(Math.sin(a / 2), 2)
            + Math.cos(Math.toRadians(lat1))
                * Math.cos(Math.toRadians(lat2))
                * Math.pow(Math.sin(b / 2), 2);
    return 12742 * Math.asin(Math.sqrt(Math.min(1, h)));
  }

  static double distance(Map<String, Object> a, Map<String, Object> b) {
    return distance(
        ((Number) a.get("lat")).doubleValue(),
        ((Number) a.get("lng")).doubleValue(),
        ((Number) b.get("lat")).doubleValue(),
        ((Number) b.get("lng")).doubleValue());
  }

  Map<String, Object> snapshot(String id, Actor actor) {
    var o = db.order(id, false);
    actor.owns(o);
    return snapshot(o);
  }

  Map<String, Object> snapshot(Map<String, Object> order) {
    Map<String, Object> out = new LinkedHashMap<>(order);
    out.remove("next_dispatch_at");
    out.put("paid", Db.bool(order, "paid"));
    String rider = Db.str(order, "rider_id");
    var location = locations.get(rider);
    out.put("rider", location);
    out.put("online", location != null);
    out.put("timestamp", Instant.now());
    Integer eta = null;
    String status = Db.str(order, "status");
    boolean terminal = Set.of("DELIVERED", "CANCELLED").contains(status);
    if (location != null && !terminal) {
      var restaurant =
          db.one("SELECT lat,lng FROM restaurants WHERE id=?", order.get("restaurant_id"));
      double km =
          status.equals("PICKED_UP")
              ? distance(location, order)
              : distance(location, restaurant) + distance(restaurant, order);
      int stopSeconds = 0;
      for (var other :
          db.list(
              "SELECT o.*,r.lat AS pickup_lat,r.lng AS pickup_lng FROM orders o JOIN restaurants r"
                  + " ON r.id=o.restaurant_id WHERE o.rider_id=? AND o.id<>? AND o.status IN"
                  + " ('READY','PICKED_UP')",
              rider,
              order.get("id"))) {
        // Conservative bounded detour for another batched stop, rather than pretending a routing
        // service exists.
        km += Math.min(distance(other, order), settings.decimal("BATCH_MAX_DETOUR_KM", 2));
        stopSeconds += 60;
      }
      eta =
          (int)
              Math.ceil(
                  km
                          * settings.decimal("ROAD_DISTANCE_FACTOR", 1.3)
                          / settings.decimal("RIDER_SPEED_KMH", 20)
                          * 3600
                      + (status.equals("PICKED_UP") ? 0 : 120)
                      + stopSeconds);
    }
    out.put("eta_seconds", eta);
    out.put("eta_estimated", eta != null);
    out.put(
        "location_state",
        rider == null ? "UNASSIGNED" : location == null ? "STALE_OR_UNAVAILABLE" : "LIVE");
    return out;
  }

  SseEmitter subscribe(String id, Actor actor) {
    snapshot(id, actor);
    var emitter = new SseEmitter(3600000L);
    var sub = new Subscription(id, actor, emitter);
    subscribers.add(sub);
    emitter.onCompletion(() -> subscribers.remove(sub));
    emitter.onTimeout(
        () -> {
          subscribers.remove(sub);
          emitter.complete();
        });
    emitter.onError(e -> subscribers.remove(sub));
    send(sub, "snapshot");
    return emitter;
  }

  void send(Subscription sub, String kind) {
    try {
      if (!sub.actor.expires().isAfter(Instant.now())) {
        sub.emitter.complete();
        subscribers.remove(sub);
        return;
      }
      sub.emitter.send(
          SseEmitter.event()
              .id(Long.toString(Instant.now().toEpochMilli()))
              .name(kind)
              .data(snapshot(sub.order, sub.actor)));
    } catch (Exception e) {
      subscribers.remove(sub);
      sub.emitter.complete();
    }
  }

  void orderEvent(String order) {
    for (var sub : subscribers) if (sub.order.equals(order)) send(sub, "snapshot");
  }

  void movement(String rider) {
    if (subscribers.isEmpty()) return;
    for (var o :
        db.list(
            "SELECT id FROM orders WHERE rider_id=? AND status IN ('READY','PICKED_UP')", rider))
      for (var sub : subscribers) if (sub.order.equals(o.get("id"))) send(sub, "location");
  }

  @Scheduled(fixedDelay = 15000)
  void heartbeat() {
    for (var sub : subscribers) send(sub, "heartbeat");
  }
}

@Configuration
class TrackingRedis {
  @Bean(destroyMethod = "shutdown")
  java.util.concurrent.ExecutorService trackingSubscriptionExecutor() {
    return Executors.newSingleThreadExecutor(
        task -> {
          Thread thread = new Thread(task, "tracking-subscription");
          thread.setDaemon(true);
          return thread;
        });
  }

  @Bean
  org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor trackingExecutor() {
    var executor = new org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor();
    executor.setCorePoolSize(2);
    executor.setMaxPoolSize(2);
    executor.setQueueCapacity(1000);
    executor.setThreadNamePrefix("tracking-");
    // Backpressure instead of unbounded thread creation or dropping an event.
    executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
    executor.setWaitForTasksToCompleteOnShutdown(true);
    executor.setAwaitTerminationSeconds(5);
    return executor;
  }

  @Bean
  RedisMessageListenerContainer trackingContainer(
      org.springframework.data.redis.connection.RedisConnectionFactory factory,
      Tracking tracking,
      @org.springframework.beans.factory.annotation.Qualifier("trackingExecutor")
          java.util.concurrent.Executor executor,
      @org.springframework.beans.factory.annotation.Qualifier("trackingSubscriptionExecutor")
          java.util.concurrent.Executor subscriptionExecutor) {
    var c = new RedisMessageListenerContainer();
    c.setConnectionFactory(factory);
    c.setTaskExecutor(executor);
    c.setSubscriptionExecutor(subscriptionExecutor);
    c.addMessageListener(
        (message, pattern) -> tracking.orderEvent(Redis.text(message.getBody())),
        new ChannelTopic("tomato:tracking"));
    c.addMessageListener(
        (message, pattern) -> tracking.movement(Redis.text(message.getBody())),
        new ChannelTopic("tomato:movement"));
    return c;
  }
}
