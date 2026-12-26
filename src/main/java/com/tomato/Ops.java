package com.tomato;

import java.util.*;
import org.springframework.stereotype.Service;

@Service
class Ops {
  record Page(List<Map<String, Object>> orders, int limit, String nextCursor, boolean hasMore) {}

  final Db db;
  final Support support;
  final Tracking tracking;

  Ops(Db db, Support support, Tracking tracking) {
    this.db = db;
    this.support = support;
    this.tracking = tracking;
  }

  Page delays(Actor actor, int limit, String cursor) {
    actor.require("ADMIN");
    ApiException.check(
        limit >= 1 && limit <= 100 && (cursor.isEmpty() || cursor.matches("[a-fA-F0-9-]{36}")),
        422,
        "VALIDATION_ERROR",
        "limit must be 1..100; cursor must be a previously returned order ID");
    // Keyset pagination remains stable as completed orders leave the active set.
    var rows =
        db.list(
            "SELECT * FROM orders WHERE status NOT IN ('DELIVERED','CANCELLED') AND id>? ORDER BY id LIMIT ?",
            cursor,
            limit + 1);
    boolean more = rows.size() > limit;
    List<Map<String, Object>> delayed = new ArrayList<>();
    for (var order : rows.subList(0, Math.min(limit, rows.size()))) {
      var snapshot = tracking.snapshot(order);
      String reason = support.classify(snapshot);
      if (Set.of("ON_TIME", "UNKNOWN").contains(reason)) continue;
      Map<String, Object> row = new LinkedHashMap<>();
      for (String key :
          List.of("id", "status", "created_at", "updated_at", "rider_id", "eta_seconds"))
        row.put(key, snapshot.get(key));
      row.put("delay_reason", reason);
      row.put("observed_at", snapshot.get("timestamp"));
      delayed.add(row);
    }
    return new Page(
        delayed,
        limit,
        rows.isEmpty() ? cursor : Db.str(rows.get(Math.min(limit, rows.size()) - 1), "id"),
        more);
  }
}
