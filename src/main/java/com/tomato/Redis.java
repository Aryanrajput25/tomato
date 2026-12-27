package com.tomato;

import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.data.redis.core.*;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
class Redis {
  final StringRedisTemplate template;
  final Performance performance;

  Redis(StringRedisTemplate template, Performance performance) {
    this.template = template;
    this.performance = performance;
  }

  Object command(String name, String... args) {
    return performance.measure("redis.command", () -> execute(name, args));
  }

  private Object execute(String name, String... args) {
    try (var connection = template.getConnectionFactory().getConnection()) {
      return ((org.springframework.data.redis.connection.lettuce.LettuceConnection) connection)
          .execute(
              name,
              output(name),
              Arrays.stream(args)
                  .map(a -> a.getBytes(StandardCharsets.UTF_8))
                  .toArray(byte[][]::new));
    }
  }

  private io.lettuce.core.output.CommandOutput<byte[], byte[], ?> output(String name) {
    var codec = io.lettuce.core.codec.ByteArrayCodec.INSTANCE;
    return switch (name) {
      case "XACK", "XDEL" -> new io.lettuce.core.output.IntegerOutput<>(codec);
      case "FLUSHDB", "XGROUP" -> new io.lettuce.core.output.StatusOutput<>(codec);
      case "XADD" -> new io.lettuce.core.output.ValueOutput<>(codec);
      case "GEOSEARCH" -> new io.lettuce.core.output.ValueListOutput<>(codec);
      default -> new io.lettuce.core.output.NestedMultiOutput<>(codec);
    };
  }

  static String text(Object x) {
    return x instanceof byte[] b ? new String(b, StandardCharsets.UTF_8) : Objects.toString(x);
  }

  static List<?> array(Object x) {
    return x instanceof List<?> list ? list : List.of();
  }

  Long lua(String script, List<String> keys, String... args) {
    return performance.measure(
        "redis.lua",
        () ->
            template.execute(new DefaultRedisScript<>(script, Long.class), keys, (Object[]) args));
  }
}
