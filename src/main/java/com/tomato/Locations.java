package com.tomato;

import java.time.Instant;
import java.util.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
class Locations {
  final Redis redis;
  final Settings settings;

  Locations(Redis redis, Settings settings) {
    this.redis = redis;
    this.settings = settings;
  }

  static final String PING =
      "redis.call('GEOADD',KEYS[1],ARGV[2],ARGV[1],ARGV[3]);"
          + " redis.call('SET',KEYS[2],ARGV[1]..','..ARGV[2]..','..ARGV[4],'EX',ARGV[5]);"
          + " redis.call('ZADD',KEYS[3],ARGV[4],ARGV[3]);"
          + " redis.call('PUBLISH','tomato:movement',ARGV[3]); return 1";

  Map<String, Object> ping(String id, Contracts.Point point) {
    // Redis GEO supports latitudes up to 85.05112878. Keep full valid coordinates in the heartbeat;
    // clamp only the search index.
    double geoLat = Math.max(-85.05112878, Math.min(85.05112878, point.lat()));
    redis.lua(
        PING,
        List.of("tomato:geo", "tomato:location:" + id, "tomato:last_seen"),
        Double.toString(geoLat),
        point.lng().toString(),
        id,
        Long.toString(Instant.now().toEpochMilli()),
        Integer.toString(settings.number("RIDER_OFFLINE_SECONDS", 60)));
    if (geoLat != point.lat())
      redis
          .template
          .opsForValue()
          .set(
              "tomato:location:" + id,
              point.lat() + "," + point.lng() + "," + Instant.now().toEpochMilli(),
              java.time.Duration.ofSeconds(settings.number("RIDER_OFFLINE_SECONDS", 60)));
    return Map.of(
        "online", true, "lat", point.lat(), "lng", point.lng(), "received_at", Instant.now());
  }

  void pingBatch(List<String> ids, Contracts.Point point) {
    if (ids.isEmpty()) return;
    List<String> args =
        new ArrayList<>(
            List.of(
                Double.toString(Math.max(-85.05112878, Math.min(85.05112878, point.lat()))),
                point.lng().toString(),
                point.lat().toString(),
                Long.toString(Instant.now().toEpochMilli()),
                Integer.toString(settings.number("RIDER_OFFLINE_SECONDS", 60))));
    args.addAll(ids);
    List<String> keys = new ArrayList<>(List.of("tomato:geo", "tomato:last_seen"));
    ids.forEach(id -> keys.add("tomato:location:" + id));
    redis.lua(
        "for i=6,#ARGV do local id=ARGV[i]; "
            + "redis.call('GEOADD',KEYS[1],ARGV[2],ARGV[1],id); "
            + "redis.call('SET',KEYS[i-3],ARGV[3]..','..ARGV[2]..','..ARGV[4],'EX',ARGV[5]); "
            + "redis.call('ZADD',KEYS[2],ARGV[4],id); "
            + "redis.call('PUBLISH','tomato:movement',id); end; return #ARGV-5",
        keys,
        args.toArray(String[]::new));
  }

  Map<String, Object> get(String id) {
    return redis.performance.measure("location.get", () -> read(id));
  }

  private Map<String, Object> read(String id) {
    if (id == null) return null;
    String value = redis.template.opsForValue().get("tomato:location:" + id);
    if (value == null) return null;
    String[] p = value.split(",");
    if (Long.parseLong(p[2])
        <= Instant.now().minusSeconds(settings.number("RIDER_OFFLINE_SECONDS", 60)).toEpochMilli())
      return null;
    return Map.of(
        "id",
        id,
        "lat",
        Double.parseDouble(p[0]),
        "lng",
        Double.parseDouble(p[1]),
        "last_seen",
        Instant.ofEpochMilli(Long.parseLong(p[2])),
        "online",
        true);
  }

  List<String> nearest(double lat, double lng, double radius) {
    return redis.performance.measure("location.nearest", () -> search(lat, lng, radius));
  }

  private List<String> search(double lat, double lng, double radius) {
    var ids =
        Redis.array(
                redis.command(
                    "GEOSEARCH",
                    "tomato:geo",
                    "FROMLONLAT",
                    Double.toString(lng),
                    Double.toString(Math.max(-85.05112878, Math.min(85.05112878, lat))),
                    "BYRADIUS",
                    Double.toString(radius),
                    "km",
                    "ASC",
                    "COUNT",
                    "500"))
            .stream()
            .map(Redis::text)
            .toList();
    if (ids.isEmpty()) return ids;
    var values =
        redis
            .template
            .opsForValue()
            .multiGet(ids.stream().map(i -> "tomato:location:" + i).toList());
    return java.util.stream.IntStream.range(0, ids.size())
        .filter(
            i ->
                values != null
                    && values.get(i) != null
                    && Long.parseLong(values.get(i).split(",")[2])
                        > Instant.now()
                            .minusSeconds(settings.number("RIDER_OFFLINE_SECONDS", 60))
                            .toEpochMilli())
        .mapToObj(ids::get)
        .toList();
  }

  @Scheduled(fixedDelayString = "${LOCATION_CLEANUP_INTERVAL_MS:5000}")
  void cleanup() {
    try {
      redis.lua(
          "local ids=redis.call('ZRANGEBYSCORE',KEYS[2],'-inf',ARGV[1],'LIMIT',0,1000); for _,id in"
              + " ipairs(ids) do redis.call('ZREM',KEYS[1],id); redis.call('ZREM',KEYS[2],id); end;"
              + " return #ids",
          List.of("tomato:geo", "tomato:last_seen"),
          Long.toString(
              Instant.now()
                  .minusSeconds(settings.number("RIDER_OFFLINE_SECONDS", 60))
                  .toEpochMilli()));
    } catch (RuntimeException e) {
      org.slf4j.LoggerFactory.getLogger(Locations.class)
          .warn("location_cleanup_failed type={}", e.getClass().getSimpleName());
    }
  }
}
