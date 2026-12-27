package com.tomato;

import java.lang.management.ManagementFactory;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Bounded stage names only: no SQL, IDs, tokens, request bodies or credentials. */
@Component
class Performance {
  record Totals(LongAdder calls, LongAdder wall, LongAdder cpu) {
    Totals() {
      this(new LongAdder(), new LongAdder(), new LongAdder());
    }
  }

  final Map<String, Totals> totals = new ConcurrentHashMap<>();
  final java.lang.management.ThreadMXBean threads = ManagementFactory.getThreadMXBean();
  final Settings settings;

  Performance(Settings settings) {
    this.settings = settings;
  }

  <T> T measure(String stage, Supplier<T> action) {
    if (!settings.flag("PERFORMANCE_LOG_ENABLED", false)) return action.get();
    long start = System.nanoTime(), cpu = cpu();
    try {
      return action.get();
    } finally {
      var t = totals.computeIfAbsent(stage, key -> new Totals());
      t.calls.increment();
      t.wall.add(System.nanoTime() - start);
      t.cpu.add(Math.max(0, cpu() - cpu));
    }
  }

  long cpu() {
    return threads.isCurrentThreadCpuTimeSupported()
        ? Math.max(0, threads.getCurrentThreadCpuTime())
        : 0;
  }

  @Scheduled(fixedDelay = 30000)
  void report() {
    if (!settings.flag("PERFORMANCE_LOG_ENABLED", false)) return;
    Map<String, Object> out = new TreeMap<>();
    totals.forEach(
        (stage, t) ->
            out.put(
                stage,
                Map.of(
                    "calls",
                    t.calls.sum(),
                    "wall_ms",
                    t.wall.sum() / 1000000,
                    "thread_cpu_ms",
                    t.cpu.sum() / 1000000)));
    try {
      org.slf4j.LoggerFactory.getLogger(Performance.class)
          .info(
              "performance={}",
              new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(out));
    } catch (java.io.IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
