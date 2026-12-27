package com.tomato;

import java.util.*;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class Db {
  final JdbcTemplate sql;
  final TransactionTemplate tx;
  final Performance performance;
  final org.springframework.context.ApplicationEventPublisher events;

  Db(
      JdbcTemplate sql,
      PlatformTransactionManager manager,
      Performance performance,
      org.springframework.context.ApplicationEventPublisher events) {
    this.sql = sql;
    this.performance = performance;
    this.events = events;
    this.tx = new TransactionTemplate(manager);
    tx.setIsolationLevel(
        org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
    tx.setPropagationBehavior(
        org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  <T> T transaction(Supplier<T> work) {
    for (int attempt = 0; ; attempt++) {
      try {
        return tx.execute(s -> work.get());
      } catch (org.springframework.dao.TransientDataAccessException e) {
        if (attempt >= 3) throw e;
      }
    }
  }

  Map<String, Object> one(String query, Object... args) {
    var rows = list(query, args);
    if (rows.isEmpty()) throw new ApiException(404, "NOT_FOUND", "Resource not found");
    return rows.get(0);
  }

  Map<String, Object> order(String id, boolean lock) {
    return one("SELECT * FROM orders WHERE id=?" + (lock ? " FOR NO KEY UPDATE" : ""), id);
  }

  int update(String query, Object... args) {
    return performance.measure("sql.update", () -> sql.update(query, args));
  }

  List<Map<String, Object>> list(String query, Object... args) {
    return performance.measure("sql.query", () -> sql.queryForList(query, args));
  }

  long count(String query, Object... args) {
    return performance.measure("sql.count", () -> sql.queryForObject(query, Long.class, args));
  }

  void event(String order, String kind) {
    update("INSERT INTO outbox_events(order_id,kind) VALUES(?,?)", order, kind);
    events.publishEvent(new OutboxReady());
  }

  void history(String order, String status) {
    update("INSERT INTO status_history(order_id,status) VALUES(?,?)", order, status);
    event(order, "TRACK");
  }

  static String id() {
    return UUID.randomUUID().toString();
  }

  static String str(Map<String, Object> row, String key) {
    return Objects.toString(row.get(key), null);
  }

  static int num(Map<String, Object> row, String key) {
    return ((Number) row.get(key)).intValue();
  }

  static boolean bool(Map<String, Object> row, String key) {
    Object v = row.get(key);
    return Boolean.TRUE.equals(v) || (v instanceof Number n && n.intValue() != 0);
  }

  static java.time.Instant instant(Object value) {
    if (value instanceof java.sql.Timestamp t) return t.toInstant();
    if (value instanceof java.time.LocalDateTime t) return t.toInstant(java.time.ZoneOffset.UTC);
    return (java.time.Instant) value;
  }
}

record OutboxReady() {}
