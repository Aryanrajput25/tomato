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
                for (int i = 0; i < n; i++) {
                  String id = Db.id();
                  db.update("INSERT INTO users(id,role) VALUES(?,?)", id, type);
                  if (type.equals("RIDER"))
                    db.update(
                        "INSERT INTO riders(id,capacity) VALUES(?,?)", id, request.capacity());
                  if (type.equals("RESTAURANT"))
                    db.update(
                        "INSERT INTO restaurants VALUES(?,?,?)",
                        id,
                        request.near().lat(),
                        request.near().lng());
                  Map<String, Object> row = new LinkedHashMap<>();
                  row.put("id", id);
                  row.put("token", tokens.issue(id, type));
                  if (type.equals("RIDER")) row.put("capacity", request.capacity());
                  rows.add(row);
                }
                out.put(type.toLowerCase() + "s", rows);
              }
              return out;
            });
    @SuppressWarnings("unchecked")
    var riders = (List<Map<String, Object>>) result.get("riders");
    for (var rider : riders) locations.ping(rider.get("id").toString(), request.near());
    return result;
  }
}
