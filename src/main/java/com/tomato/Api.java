package com.tomato;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import java.util.*;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@Validated
@SecurityRequirement(name = "bearerAuth")
class Api {
  final Evaluation evaluation;
  final Orders orders;
  final Payments payments;
  final Locations locations;
  final Tracking tracking;
  final Support support;
  final Db db;

  Api(
      Evaluation evaluation,
      Orders orders,
      Payments payments,
      Locations locations,
      Tracking tracking,
      Support support,
      Db db) {
    this.evaluation = evaluation;
    this.orders = orders;
    this.payments = payments;
    this.locations = locations;
    this.tracking = tracking;
    this.support = support;
    this.db = db;
  }

  @PostMapping("/api/eval/actors")
  ResponseEntity<?> actors(@Valid @RequestBody Contracts.Eval body) {
    return ResponseEntity.status(201).body(evaluation.create(body));
  }

  @PostMapping("/api/orders")
  ResponseEntity<?> create(
      @AuthenticationPrincipal Jwt jwt,
      @RequestHeader("Idempotency-Key") String key,
      @Valid @RequestBody Contracts.Create body) {
    var result = orders.create(Actor.of(jwt), body, key);
    return ResponseEntity.status(result.replayed() ? 200 : 201).body(result.order());
  }

  @GetMapping("/api/orders/{id}")
  Object get(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
    return tracking.snapshot(id, Actor.of(jwt));
  }

  @PostMapping("/api/orders/{id}/status")
  Object status(
      @AuthenticationPrincipal Jwt jwt,
      @PathVariable String id,
      @Valid @RequestBody Contracts.Status body) {
    return orders.transition(Actor.of(jwt), id, body.status());
  }

  @GetMapping(value = "/api/orders/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  SseEmitter track(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
    return tracking.subscribe(id, Actor.of(jwt));
  }

  @PostMapping("/api/riders/{id}/location")
  Object location(
      @AuthenticationPrincipal Jwt jwt,
      @PathVariable String id,
      @Valid @RequestBody Contracts.Point body) {
    Actor.of(jwt).rider(id);
    db.one("SELECT id FROM riders WHERE id=?", id);
    return locations.ping(id, body);
  }

  @GetMapping("/api/riders/{id}/offers")
  Object offers(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
    return Map.of("offers", orders.offers(Actor.of(jwt), id));
  }

  @PostMapping("/api/riders/{id}/offers/{offerId}/accept")
  Object accept(
      @AuthenticationPrincipal Jwt jwt, @PathVariable String id, @PathVariable String offerId) {
    return orders.accept(Actor.of(jwt), id, offerId);
  }

  @PostMapping("/api/payments/webhook")
  Object payment(
      @RequestHeader(value = "X-Signature", required = false) String signature,
      @RequestBody byte[] body) {
    return payments.webhook(body, signature);
  }

  @PostMapping("/api/support/ask")
  Object ask(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Contracts.Ask body) {
    return support.ask(Actor.of(jwt), body);
  }
}
