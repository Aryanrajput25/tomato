# Tomato Live

Backend for food-delivery order dispatch and live tracking. When an order is ready, it is offered to the nearest available rider, and the customer follows the rider live with an ETA.

**Live:** https://tomato-aryan.indiasouthcentral.cloudapp.azure.com  
**API docs:** https://tomato-aryan.indiasouthcentral.cloudapp.azure.com/docs  
**Design notes:** [ARCHITECTURE.md](ARCHITECTURE.md)

## Stack

Java 17, Spring Boot 3, PostgreSQL 17, Redis 7.4, Docker Compose, Caddy (HTTPS) on an Azure VM.

## Features

- JWT auth with customer, restaurant, rider and admin roles
- Order state machine: `PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED`, cancellable before pickup
- Idempotent order creation
- Rider locations in Redis GEO; riders silent for 60 seconds go offline
- Asynchronous dispatch with 30-second offers and no double assignment
- Live tracking over Server-Sent Events
- Signed, replay-safe payment webhook
- AI support answers from real order data, with delay reasons for ops
- Bonus: two-order batching, surge-aware radius, rate limiting

## Run locally

Needs Docker with Compose.

```sh
cp .env.example .env      # set JWT_SECRET to a random value of 32+ characters
docker compose up --build -d
curl http://localhost:8080/actuator/health
```

API docs are then at http://localhost:8080/docs.

## API

| Method | Route | Who |
|---|---|---|
| POST | `/api/auth/register` | Public (creates a customer) |
| POST | `/api/auth/login` | Public |
| POST | `/api/orders` | Customer; needs `Idempotency-Key` |
| GET | `/api/orders/{id}` | Customer, restaurant or rider on the order; admin |
| POST | `/api/orders/{id}/status` | Restaurant, rider, customer (cancel), admin |
| GET | `/api/orders/{id}/track` | Same as reading the order (SSE) |
| POST | `/api/riders/{id}/location` | That rider; admin |
| GET | `/api/riders/{id}/offers` | That rider; admin |
| POST | `/api/riders/{id}/offers/{offerId}/accept` | That rider; admin |
| POST | `/api/payments/webhook` | Payment provider (HMAC signature) |
| POST | `/api/support/ask` | Anyone allowed to read the order |
| GET | `/api/ops/delays` | Admin |
| POST | `/api/eval/actors` | Test hook, only if `EVAL_MODE_ENABLED=true` |

Send the token as `Authorization: Bearer <token>`. Errors share one shape:

```json
{"error": {"code": "...", "message": "...", "request_id": "..."}}
```

### Order flow

1. `POST /api/orders`
   ```json
   {"restaurant_id": "...", "total": 250, "delivery_location": {"lat": 12.976, "lng": 77.598}}
   ```
2. The payment provider calls the webhook.
3. The restaurant sets `{"status": "ACCEPTED"}`, then `{"status": "READY"}`.
4. The rider reads their offers and accepts one within 30 seconds.
5. The rider sets `PICKED_UP`, then `DELIVERED`, sending `{"lat": ..., "lng": ...}` every 5 seconds.

### Payment webhook

```
POST /api/payments/webhook
X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")>

{"id": "evt_1", "type": "payment.succeeded", "data": {"order_id": "...", "amount": 250}}
```

Signatures older or newer than 300 seconds are rejected.

### Live tracking

```sh
curl -N -H "Authorization: Bearer $TOKEN" http://localhost:8080/api/orders/$ORDER_ID/track
```

The stream sends the current state first, then updates on location and status changes, plus a snapshot every 15 seconds.

### AI support

```json
{"order_id": "...", "question": "Why is my order late?"}
```

The model gets order facts through a tool call, and the reply is built from those facts. Without a working model, the reply is a template marked `grounded_fallback`.

## Configuration

| Variable | Purpose |
|---|---|
| `JWT_SECRET` | Required, 32+ characters |
| `PAYMENT_WEBHOOK_SECRET` | Required |
| `EVAL_MODE_ENABLED` | Enables the test hook (default `false`) |
| `AI_API_KEY`, `AI_MODEL`, `AI_BASE_URL` | Any OpenAI-compatible provider |
| `ADMIN_BOOTSTRAP_ENABLED`, `ADMIN_EMAIL`, `ADMIN_PASSWORD` | Creates the first admin |
| `OFFER_TIMEOUT_SECONDS`, `RIDER_OFFLINE_SECONDS` | Default `30` and `60` |

## Tests and simulator

```sh
./mvnw verify      # needs Java 17 and a running Docker daemon
PAYMENT_WEBHOOK_SECRET=whsec_aiopen_r2_test node scripts/simulate.mjs --orders=200 --duration=60
```

The simulator needs Node 20+ and a server with the test hook enabled. Add `--url=https://...` to target a deployment.
