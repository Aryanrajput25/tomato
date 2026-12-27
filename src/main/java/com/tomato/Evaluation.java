package com.tomato;

import java.util.*;
import org.springframework.stereotype.Service;

@Service
class Evaluation {
  final Db db;
  final Tokens tokens;
  final Settings settings;
  final Locations locations;

  Evaluation(Db db, Tokens tokens, Settings settings, Locations locations) {
    this.db = db;
    this.tokens = tokens;
    this.settings = settings;
    this.locations = locations;
  }

  Map<String, Object> create(Contracts.Eval request) {
    return db.performance.measure("actors.total", () -> provision(request));
  }

  private Map<String, Object> provision(Contracts.Eval request) {
    ApiException.check(settings.flag("EVAL_MODE_ENABLED", false), 404, "NOT_FOUND", "Not found");
    Map<String, Object> result =
        db.transaction(
            () -> {
              Map<String, Object> out = new LinkedHashMap<>();
              for (String type : List.of("RIDER", "RESTAURANT", "CUSTOMER")) {
                int n =
                    switch (type) {
                      case "RIDER" -> request.riders();
                      case "RESTAURANT" -> request.restaurants();
                      default -> request.customers();
                    };
                List<Map<String, Object>> rows = new ArrayList<>();
                List<Object[]> users = new ArrayList<>(), details = new ArrayList<>();
                for (int i = 0; i < n; i++) {
                  String id = Db.id();
                  users.add(new Object[] {id, type});
                  if (type.equals("RIDER")) details.add(new Object[] {id, request.capacity()});
                  if (type.equals("RESTAURANT"))
                    details.add(new Object[] {id, request.near().lat(), request.near().lng()});
                  Map<String, Object> row = new LinkedHashMap<>();
                  row.put("id", id);
                  row.put("token", tokens.issue(id, type));
                  if (type.equals("RIDER")) row.put("capacity", request.capacity());
                  rows.add(row);
                }
                if (!users.isEmpty())
                  db.sql.batchUpdate("INSERT INTO users(id,role) VALUES(?,?)", users);
                if (!details.isEmpty())
                  db.sql.batchUpdate(
                      type.equals("RIDER")
                          ? "INSERT INTO riders(id,capacity) VALUES(?,?)"
                          : "INSERT INTO restaurants(id,lat,lng) VALUES(?,?,?)",
                      details);
                out.put(type.toLowerCase(Locale.ROOT) + "s", rows);
              }
              return out;
            });
    @SuppressWarnings("unchecked")
    var riders = (List<Map<String, Object>>) result.get("riders");
    db.performance.measure(
        "actors.redis",
        () -> {
          locations.pingBatch(
              riders.stream().map(rider -> rider.get("id").toString()).toList(), request.near());
          return null;
        });
    return result;
  }
}
