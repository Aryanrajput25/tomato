package com.tomato;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
class Orders {
  final Db db;
  final Tracking tracking;
  final Locations locations;

  Orders(Db db, Tracking tracking, Locations locations) {
    this.db = db;
    this.tracking = tracking;
    this.locations = locations;
  }

  static String fingerprint(String value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  record Created(Map<String, Object> order, boolean replayed) {}

  Created create(Actor actor, Contracts.Create input, String key) {
    actor.require("CUSTOMER");
    ApiException.check(
        key != null && !key.isBlank() && key.length() <= 200,
        422,
        "VALIDATION_ERROR",
        "Idempotency-Key must contain 1 to 200 characters");
    String hash =
        fingerprint(
            input.restaurantId()
                + "|"
                + input.total().stripTrailingZeros().toPlainString()
                + "|"
                + input.load()
                + "|"
                + input.deliveryLocation().lat()
                + "|"
                + input.deliveryLocation().lng());
    var created =
        db.transaction(
            () -> {
              db.one(
                  "SELECT id FROM users WHERE id=? AND role='CUSTOMER' FOR NO KEY UPDATE",
                  actor.id());
              var prior =
                  db.list(
                      "SELECT * FROM idempotency WHERE customer_id=? AND request_key=?",
                      actor.id(),
                      key);
              if (!prior.isEmpty()) {
                var row = prior.get(0);
                ApiException.check(
                    hash.equals(row.get("fingerprint")),
                    409,
                    "IDEMPOTENCY_CONFLICT",
                    "Key reused with different payload");
                return new Created(db.order(Db.str(row, "order_id"), false), true);
              }
              ApiException.check(
                  db.count("SELECT COUNT(*) FROM restaurants WHERE id=?", input.restaurantId())
                      == 1,
                  422,
                  "VALIDATION_ERROR",
                  "Unknown restaurant_id");
              String id = Db.id();
              db.update(
                  "INSERT INTO orders(id,customer_id,restaurant_id,total,units,lat,lng)"
                      + " VALUES(?,?,?,?,?,?,?)",
                  id,
                  actor.id(),
                  input.restaurantId(),
                  input.total(),
                  input.load(),
                  input.deliveryLocation().lat(),
                  input.deliveryLocation().lng());
              db.update("INSERT INTO idempotency VALUES(?,?,?,?)", actor.id(), key, hash, id);
              db.history(id, "PLACED");
              return new Created(db.order(id, false), false);
            });
    return new Created(tracking.snapshot(created.order()), created.replayed());
  }

  Map<String, Object> transition(Actor actor, String id, String target) {
    return tracking.snapshot(
        db.transaction(
            () -> {
              var o = db.order(id, true);
              actor.owns(o);
              String current = Db.str(o, "status");
              if (target.equals("CANCELLED")) {
                actor.require("CUSTOMER", "RESTAURANT", "ADMIN");
                ApiException.check(
                    Set.of("PLACED", "ACCEPTED", "READY").contains(current),
                    409,
                    "INVALID_TRANSITION",
                    "Cancellation allowed only before pickup");
              } else {
                if (Set.of("ACCEPTED", "READY").contains(target))
                  actor.require("RESTAURANT", "ADMIN");
                else actor.require("RIDER", "ADMIN");
                var next =
                    Map.of(
                        "PLACED",
                        "ACCEPTED",
                        "ACCEPTED",
                        "READY",
                        "READY",
                        "PICKED_UP",
                        "PICKED_UP",
                        "DELIVERED");
                ApiException.check(
                    target.equals(next.get(current)),
                    409,
                    "INVALID_TRANSITION",
                    "Illegal order transition");
                if (target.equals("ACCEPTED"))
                  ApiException.check(
                      Db.bool(o, "paid"),
                      409,
                      "PAYMENT_REQUIRED",
                      "Payment required before acceptance");
                if (target.equals("PICKED_UP"))
                  ApiException.check(
                      o.get("rider_id") != null,
                      409,
                      "RIDER_REQUIRED",
                      "Assigned rider required before pickup");
              }
              if (Set.of("CANCELLED", "DELIVERED").contains(target)) release(o);
              db.update(
                  "UPDATE orders SET"
                      + " status=?,updated_at=clock_timestamp(),next_dispatch_at=clock_timestamp()"
                      + " WHERE id=?",
                  target,
                  id);
              db.history(id, target);
              if (target.equals("READY")) db.event(id, "DISPATCH");
              return db.order(id, false);
            }));
  }

  void release(Map<String, Object> order) {
    String id = Db.str(order, "id"), rider = Db.str(order, "rider_id");
    var pending = db.list("SELECT * FROM offers WHERE order_id=? AND state='PENDING'", id);
    if (rider == null && !pending.isEmpty()) rider = Db.str(pending.get(0), "rider_id");
    if (rider == null) return;
    db.one("SELECT id FROM riders WHERE id=? FOR NO KEY UPDATE", rider);
    if (!pending.isEmpty()) {
      var offer =
          db.one("SELECT * FROM offers WHERE id=? FOR NO KEY UPDATE", pending.get(0).get("id"));
      if (db.update(
              "UPDATE offers SET state='CANCELLED' WHERE id=? AND state='PENDING'", offer.get("id"))
          == 1)
        db.update("UPDATE riders SET reserved=reserved-? WHERE id=?", offer.get("units"), rider);
    }
    if (db.update("UPDATE assignments SET released=TRUE WHERE order_id=? AND released=FALSE", id)
        == 1) db.update("UPDATE riders SET active=active-? WHERE id=?", order.get("units"), rider);
  }

  Map<String, Object> accept(Actor actor, String rider, String offerId) {
    actor.rider(rider);
    var preliminary =
        db.one("SELECT order_id FROM offers WHERE id=? AND rider_id=?", offerId, rider);
    return tracking.snapshot(
        db.transaction(
            () -> {
              var order = db.order(Db.str(preliminary, "order_id"), true);
              db.one("SELECT * FROM riders WHERE id=? FOR NO KEY UPDATE", rider);
              var offer =
                  db.one(
                      "SELECT * FROM offers WHERE id=? AND rider_id=? FOR NO KEY UPDATE",
                      offerId,
                      rider);
              if ("ACCEPTED".equals(offer.get("state")) && rider.equals(order.get("rider_id")))
                return order;
              boolean unexpired =
                  db.count(
                          "SELECT COUNT(*) FROM offers WHERE id=? AND"
                              + " expires_at>clock_timestamp()",
                          offerId)
                      == 1;
              ApiException.check(
                  "PENDING".equals(offer.get("state")) && unexpired,
                  409,
                  "OFFER_EXPIRED",
                  "Offer no longer available");
              ApiException.check(
                  "READY".equals(order.get("status")) && order.get("rider_id") == null,
                  409,
                  "ALREADY_ASSIGNED",
                  "Order not available");
              ApiException.check(
                  locations.get(rider) != null, 409, "RIDER_OFFLINE", "Send a fresh location ping");
              db.update("UPDATE offers SET state='ACCEPTED' WHERE id=?", offerId);
              db.update(
                  "INSERT INTO assignments(order_id,rider_id,units) VALUES(?,?,?)",
                  order.get("id"),
                  rider,
                  order.get("units"));
              db.update(
                  "UPDATE riders SET reserved=reserved-?,active=active+? WHERE id=?",
                  order.get("units"),
                  order.get("units"),
                  rider);
              db.update(
                  "UPDATE orders SET rider_id=?,updated_at=clock_timestamp() WHERE id=?",
                  rider,
                  order.get("id"));
              db.event(Db.str(order, "id"), "TRACK");
              return db.order(Db.str(order, "id"), false);
            }));
  }

  List<Map<String, Object>> offers(Actor actor, String rider) {
    actor.rider(rider);
    if (locations.get(rider) == null) return List.of();
    return db.list(
        "SELECT f.id AS offer_id,f.order_id,f.expires_at FROM offers f JOIN orders o ON"
            + " o.id=f.order_id WHERE f.rider_id=? AND f.state='PENDING' AND"
            + " f.expires_at>clock_timestamp() AND o.status='READY' AND o.rider_id IS NULL",
        rider);
  }
}
