package com.tomato;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.models.media.*;
import io.swagger.v3.oas.models.responses.ApiResponse;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.*;

@Configuration
class ApiSchemas {
  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  record Credential(String id, String token) {}

  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  record RiderCredential(String id, String token, int capacity) {}

  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  record EvalResult(
      List<RiderCredential> riders, List<Credential> restaurants, List<Credential> customers) {}

  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  record Offer(String offerId, String orderId, Instant expiresAt) {}

  record Offers(List<Offer> offers) {}

  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  record RiderLocation(String id, double lat, double lng, Instant lastSeen, boolean online) {}

  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  record OrderView(
      @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String id,
      @Schema(
              requiredMode = Schema.RequiredMode.REQUIRED,
              allowableValues = {
                "PLACED",
                "ACCEPTED",
                "READY",
                "PICKED_UP",
                "DELIVERED",
                "CANCELLED"
              })
          String status,
      @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "250.00") BigDecimal total,
      String customerId,
      String restaurantId,
      String riderId,
      int units,
      double lat,
      double lng,
      boolean paid,
      RiderLocation rider,
      boolean online,
      Integer etaSeconds,
      boolean etaEstimated,
      String locationState,
      Instant createdAt,
      Instant updatedAt,
      Instant timestamp) {}

  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  record LocationResult(boolean online, double lat, double lng, Instant receivedAt) {}

  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  record PaymentData(String orderId, @Schema(example = "250") BigDecimal amount) {}

  record Webhook(
      @Schema(example = "evt_123") String id,
      @Schema(example = "payment.succeeded") String type,
      PaymentData data) {}

  record PaymentResult(boolean received, boolean duplicate) {}

  record ToolCall(String name, Map<String, String> arguments) {}

  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  record SupportResult(
      String answer,
      String orderId,
      String status,
      Integer etaSeconds,
      String delayReason,
      @Schema(allowableValues = {"ai_tool_call", "grounded_fallback"}) String mode,
      RiderLocation rider,
      List<ToolCall> toolCalls,
      List<String> providerRequestIds,
      Map<String, Object> evidence,
      String limitation) {}

  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  record ErrorDetail(String code, String message, String requestId) {}

  record ErrorResult(ErrorDetail error) {}

  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  record Delay(
      String id,
      String status,
      String delayReason,
      String riderId,
      Integer etaSeconds,
      Instant createdAt,
      Instant updatedAt,
      Instant observedAt) {}

  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  record DelayPage(List<Delay> orders, int limit, String nextCursor, boolean hasMore) {}

  @Bean
  OpenApiCustomizer preciseContracts() {
    return api -> {
      for (Class<?> type :
          List.of(
              OrderView.class,
              EvalResult.class,
              Offers.class,
              LocationResult.class,
              Webhook.class,
              PaymentResult.class,
              SupportResult.class,
              ErrorResult.class,
              DelayPage.class,
              Accounts.Session.class))
        ModelConverters.getInstance().readAll(type).forEach(api.getComponents()::addSchemas);
      Map<String, String> responses =
          Map.ofEntries(
              Map.entry("/api/eval/actors", "EvalResult"),
              Map.entry("/api/orders", "OrderView"),
              Map.entry("/api/orders/{id}", "OrderView"),
              Map.entry("/api/orders/{id}/status", "OrderView"),
              Map.entry("/api/riders/{id}/location", "LocationResult"),
              Map.entry("/api/riders/{id}/offers", "Offers"),
              Map.entry("/api/riders/{id}/offers/{offerId}/accept", "OrderView"),
              Map.entry("/api/payments/webhook", "PaymentResult"),
              Map.entry("/api/support/ask", "SupportResult"),
              Map.entry("/api/auth/register", "Session"),
              Map.entry("/api/auth/login", "Session"),
              Map.entry("/api/ops/delays", "DelayPage"));
      api.getPaths()
          .forEach(
              (path, item) ->
                  item.readOperations()
                      .forEach(
                          op -> {
                            if (path.equals("/api/eval/actors")
                                || path.equals("/api/payments/webhook")
                                || path.startsWith("/api/auth/")) op.setSecurity(List.of());
                            for (String code :
                                List.of(
                                    "400", "401", "403", "404", "409", "413", "415", "422", "429",
                                    "503"))
                              op.getResponses()
                                  .addApiResponse(
                                      code,
                                      new ApiResponse()
                                          .description(
                                              switch (code) {
                                                case "400" -> "Malformed JSON";
                                                case "401" ->
                                                    "Invalid authentication or webhook signature";
                                                case "403" -> "Role or ownership denied";
                                                case "404" ->
                                                    "Resource missing or evaluator disabled";
                                                case "409" ->
                                                    "State, idempotency or account conflict";
                                                case "413" -> "Body exceeds 64 KiB";
                                                case "415" -> "Unsupported Content-Type";
                                                case "422" -> "Invalid fields";
                                                case "429" ->
                                                    "Rate limit exceeded; see Retry-After";
                                                default -> "Transient dependency failure; retry";
                                              })
                                          .content(content("ErrorResult", "application/json")));
                            String type = responses.get(path);
                            if (type != null) {
                              op.getResponses()
                                  .addApiResponse(
                                      "200",
                                      new ApiResponse()
                                          .description("Success")
                                          .content(content(type, "application/json")));
                              if (path.equals("/api/orders")
                                  || path.equals("/api/eval/actors")
                                  || path.equals("/api/auth/register"))
                                op.getResponses()
                                    .addApiResponse(
                                        "201",
                                        new ApiResponse()
                                            .description("Created")
                                            .content(content(type, "application/json")));
                              if (path.equals("/api/eval/actors")
                                  || path.equals("/api/auth/register"))
                                op.getResponses().remove("200");
                            }
                            if (path.equals("/api/payments/webhook")) {
                              op.getRequestBody()
                                  .setContent(content("Webhook", "application/json"));
                              op.setDescription(
                                  "X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, timestamp + '.' + original body bytes)>. Tolerance ±300 seconds. JSON is parsed after signature verification; event IDs are durable and idempotent.");
                            }
                            if (path.endsWith("/track")) {
                              op.setDescription(
                                  "Authenticated SSE: initial snapshot, location/status/assignment updates and 15-second heartbeat. Every data event uses OrderView. Reconnect for current state; Last-Event-ID is not durable replay. Subscription ends on JWT expiry/disconnect.");
                              op.getResponses()
                                  .addApiResponse(
                                      "200",
                                      new ApiResponse()
                                          .description("SSE events: id, event, data JSON")
                                          .content(content("OrderView", "text/event-stream")));
                            }
                            if (path.equals("/api/ops/delays"))
                              op.setDescription(
                                  "ADMIN only. Scan at most limit (1..100) live orders per call using an order-ID keyset cursor. Follow next_cursor while has_more, even if a page has no delayed orders. Results use live operational classifications.");
                            if (path.equals("/api/eval/actors"))
                              op.setDescription(
                                  "Unauthenticated only with EVAL_MODE_ENABLED=true. Creates persistent actors and usable nearby locations; disabled by default.");
                          }));
      api.getComponents()
          .getSchemas()
          .get("Webhook")
          .example(
              Map.of(
                  "id",
                  "evt_123",
                  "type",
                  "payment.succeeded",
                  "data",
                  Map.of("order_id", "order-uuid", "amount", 250)));
      api.getComponents()
          .getSchemas()
          .get("EvalResult")
          .example(
              Map.of(
                  "riders",
                  List.of(Map.of("id", "rider-uuid", "token", "jwt", "capacity", 2)),
                  "restaurants",
                  List.of(Map.of("id", "restaurant-uuid", "token", "jwt")),
                  "customers",
                  List.of(Map.of("id", "customer-uuid", "token", "jwt"))));
      api.getComponents()
          .getSchemas()
          .get("Offers")
          .example(
              Map.of(
                  "offers",
                  List.of(
                      Map.of(
                          "offer_id",
                          "offer-uuid",
                          "order_id",
                          "order-uuid",
                          "expires_at",
                          "2026-12-26T12:00:30Z"))));
    };
  }

  static Content content(String type, String media) {
    return new Content()
        .addMediaType(
            media,
            new MediaType()
                .schema(
                    new io.swagger.v3.oas.models.media.Schema<>()
                        .$ref("#/components/schemas/" + type)));
  }
}
