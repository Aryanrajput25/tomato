package com.tomato;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Service;

@Service
class Payments {
  final Db db;
  final Settings settings;
  final ObjectMapper json;

  Payments(Db db, Settings settings, ObjectMapper json) {
    this.db = db;
    this.settings = settings;
    this.json = json;
  }

  Map<String, Object> webhook(String raw, String signature) {
    return webhook(raw.getBytes(StandardCharsets.UTF_8), signature);
  }

  Map<String, Object> webhook(byte[] rawBytes, String signature) {
    ApiException.check(rawBytes.length <= 65536, 413, "BODY_TOO_LARGE", "Webhook exceeds 64 KiB");
    Map<String, String> parts = new HashMap<>();
    if (signature != null)
      for (String part : signature.split(",")) {
        String[] p = part.trim().split("=", 2);
        if (p.length == 2) parts.put(p[0], p[1]);
      }
    try {
      long t = Long.parseLong(parts.getOrDefault("t", ""));
      ApiException.check(
          t >= Instant.now().getEpochSecond() - 300 && t <= Instant.now().getEpochSecond() + 300,
          401,
          "INVALID_SIGNATURE",
          "Stale signature");
      String secret = settings.text("PAYMENT_WEBHOOK_SECRET", "");
      ApiException.check(
          !secret.isBlank(), 503, "PAYMENT_UNCONFIGURED", "Payment verification is not configured");
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      mac.update((parts.get("t") + ".").getBytes(StandardCharsets.UTF_8));
      ApiException.check(
          MessageDigest.isEqual(
              mac.doFinal(rawBytes), HexFormat.of().parseHex(parts.getOrDefault("v1", ""))),
          401,
          "INVALID_SIGNATURE",
          "Invalid signature");
    } catch (ApiException e) {
      throw e;
    } catch (Exception e) {
      throw new ApiException(401, "INVALID_SIGNATURE", "Invalid signature");
    }
    com.fasterxml.jackson.databind.JsonNode body;
    try {
      body = json.readTree(rawBytes);
    } catch (Exception e) {
      throw new ApiException(422, "VALIDATION_ERROR", "Invalid webhook JSON");
    }
    ApiException.check(
        body != null && body.isObject(), 422, "VALIDATION_ERROR", "Webhook must be a JSON object");
    String event = body.path("id").asText(""),
        type = body.path("type").asText(""),
        order = body.path("data").path("order_id").asText("");
    var amount = body.path("data").path("amount");
    ApiException.check(
        body.path("id").isTextual()
            && body.path("type").isTextual()
            && body.path("data").path("order_id").isTextual()
            && !event.isBlank()
            && event.length() <= 200
            && type.equals("payment.succeeded")
            && !order.isBlank()
            && order.length() <= 36
            && amount.isNumber()
            && amount.decimalValue().signum() > 0
            && amount.decimalValue().compareTo(new java.math.BigDecimal("9999999999.99")) <= 0
            && amount.decimalValue().stripTrailingZeros().scale() <= 2,
        422,
        "VALIDATION_ERROR",
        "Invalid payment event");
    String hash =
        Orders.fingerprint(
            type + "|" + order + "|" + amount.decimalValue().stripTrailingZeros().toPlainString());
    return db.transaction(
        () -> {
          var o = db.order(order, true);
          var prior = db.list("SELECT * FROM webhook_events WHERE id=?", event);
          if (!prior.isEmpty()) {
            ApiException.check(
                hash.equals(prior.get(0).get("fingerprint")),
                409,
                "EVENT_CONFLICT",
                "Event ID reused with different data");
            return Map.of("received", true, "duplicate", true);
          }
          ApiException.check(
              ((java.math.BigDecimal) o.get("total")).compareTo(amount.decimalValue()) == 0,
              409,
              "AMOUNT_MISMATCH",
              "Payment amount must match order total");
          ApiException.check(
              !"CANCELLED".equals(o.get("status")),
              409,
              "ORDER_CANCELLED",
              "Cancelled order requires manual refund");
          db.update(
              "INSERT INTO webhook_events(id,fingerprint,order_id) VALUES(?,?,?)",
              event,
              hash,
              order);
          if (db.count("SELECT COUNT(*) FROM payments WHERE order_id=?", order) == 0)
            db.update(
                "INSERT INTO payments(order_id,event_id,amount) VALUES(?,?,?)",
                order,
                event,
                amount.decimalValue());
          db.update(
              "UPDATE orders SET paid=TRUE,updated_at=CURRENT_TIMESTAMP(6) WHERE id=?", order);
          db.event(order, "TRACK");
          return Map.of("received", true, "duplicate", false);
        });
  }
}
