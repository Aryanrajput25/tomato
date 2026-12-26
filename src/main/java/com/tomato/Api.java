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
  final Accounts accounts;
  final Ops ops;

  Api(
      Evaluation evaluation,
      Orders orders,
      Payments payments,
      Locations locations,
      Tracking tracking,
      Support support,
      Db db,
      Accounts accounts,
      Ops ops) {
    this.accounts = accounts;
    this.ops = ops;
    this.evaluation = evaluation;
    this.orders = orders;
    this.payments = payments;
    this.locations = locations;
    this.tracking = tracking;
    this.support = support;
    this.db = db;
  }

  @PostMapping(value = "/api/auth/register", consumes = MediaType.APPLICATION_JSON_VALUE)
  @org.springframework.web.bind.annotation.ResponseStatus(HttpStatus.CREATED)
  Accounts.Session register(@Valid @RequestBody Accounts.Register body) {
    return accounts.register(body);
  }

  @PostMapping(value = "/api/auth/login", consumes = MediaType.APPLICATION_JSON_VALUE)
  Accounts.Session login(@Valid @RequestBody Accounts.Login body) {
    return accounts.login(body);
  }

  @GetMapping("/api/ops/delays")
  Ops.Page delays(
      @AuthenticationPrincipal Jwt jwt,
      @RequestParam(defaultValue = "50") int limit,
      @RequestParam(defaultValue = "") String cursor) {
    return ops.delays(Actor.of(jwt), limit, cursor);
  }

  @PostMapping(value = "/api/eval/actors", consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<?> actors(@Valid @RequestBody Contracts.Eval body) {
    return ResponseEntity.status(201).body(evaluation.create(body));
  }

  @PostMapping(value = "/api/orders", consumes = MediaType.APPLICATION_JSON_VALUE)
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

  @PostMapping(value = "/api/orders/{id}/status", consumes = MediaType.APPLICATION_JSON_VALUE)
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

  @PostMapping(value = "/api/riders/{id}/location", consumes = MediaType.APPLICATION_JSON_VALUE)
  Object location(
      @AuthenticationPrincipal Jwt jwt,
      @PathVariable String id,
      @Valid @RequestBody Contracts.Point body,
      jakarta.servlet.http.HttpServletRequest request) {
    Actor.of(jwt).rider(id);
    if (Objects.equals(jwt.getSubject(), id))
      ApiException.check(
          Boolean.TRUE.equals(request.getAttribute("tomato.rider_exists")),
          404,
          "NOT_FOUND",
          "Rider not found");
    else db.one("SELECT id FROM riders WHERE id=?", id);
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

  @PostMapping(value = "/api/payments/webhook", consumes = MediaType.APPLICATION_JSON_VALUE)
  Object payment(
      @RequestHeader(value = "X-Signature", required = false) String signature,
      @RequestBody byte[] body) {
    return payments.webhook(body, signature);
  }

  @PostMapping(value = "/api/support/ask", consumes = MediaType.APPLICATION_JSON_VALUE)
  Object ask(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Contracts.Ask body) {
    return support.ask(Actor.of(jwt), body);
  }
}
