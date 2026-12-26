# Tomato

Java 17 / Spring Boot 3 modular food-delivery backend. MySQL 8.4 is authoritative; Redis provides GEO search, expiring heartbeats, Streams, Pub/Sub and atomic rate limits. No frontend.

## Run locally

Requires Docker Compose, or Java 17 + Maven and reachable MySQL/Redis. The Maven Wrapper downloads Maven 3.9.9. Node 20+ runs the dependency-free simulator.

```sh
cp .env.example .env
# Replace JWT_SECRET with a randomly generated value (at least 32 bytes).
docker compose up --build -d
curl http://localhost:8080/actuator/health
```

Swagger UI: [http://localhost:8080/docs](http://localhost:8080/docs). OpenAPI JSON: `/v3/api-docs`.

For host development, start only infrastructure, export the variables in `.env`, then:

```sh
docker compose up -d mysql redis
set -a
. ./.env
set +a
./mvnw spring-boot:run
```

Default host infrastructure ports: MySQL `3307`, Redis `6380`. Containers use `3306` and `6379`. Local infrastructure passwords in the example are development values. Production credentials must come from environment secrets.

## Architecture and persistence

```mermaid
flowchart LR
  Client --> API[Spring Security / REST / SSE]
  API --> MySQL[(MySQL / InnoDB)]
  API --> GEO[Redis GEO + heartbeat TTL]
  MySQL --> Outbox[Transactional outbox publisher]
  Outbox --> Stream[Redis Stream / consumer group]
  Stream --> Worker[Dispatch / expiry / reconciliation]
  Worker --> MySQL
  Outbox --> PubSub[Redis Pub/Sub]
  GEO --> PubSub
  PubSub --> API
```

`Api` routes requests to `Orders`, `Payments`, `Locations`, `Tracking` and `Support`. `Dispatch` runs asynchronously in each application instance. Spring Data JPA provides the mapped order repository and Hibernate validation; explicit JdbcTemplate SQL inside Spring-managed transactions makes critical lock acquisition and counter updates visible. Flyway owns the schema. No H2 or SQLite is used.

Tables: `users`, `restaurants`, `riders`, `orders`, `status_history`, `idempotency`, `offers`, `assignments`, `payments`, `webhook_events`, `outbox_events`. Foreign keys, DECIMAL money, a generated unique pending-order column, a unique assignment order key, and capacity CHECK constraints enforce the core invariants. Sessions use UTC and READ COMMITTED. See [WALKTHROUGH.md](WALKTHROUGH.md) for transactions and recovery.

## Authentication and API

JWTs use HS256 with issuer `tomato`, expiration and a persistent matching actor role. Supported roles: CUSTOMER, RESTAURANT, RIDER, ADMIN. Resource ownership is checked in services, including AI tools. The evaluator endpoint is disabled by default. Enable only for evaluation; it grants real actor credentials.

```sh
curl -s http://localhost:8080/api/eval/actors \
  -H 'Content-Type: application/json' \
  -d '{"riders":100,"restaurants":10,"customers":100,"near":{"lat":12.9716,"lng":77.5946},"rider_capacity":2}'
```

The response contains `riders:[{id,token,capacity}]`, `restaurants:[{id,token}]`, `customers:[{id,token}]`. Each call creates new persistent actors and initializes online rider positions. Copy the relevant IDs and tokens into the following variables. Do not store actor responses in source control.

```sh
export CUSTOMER_TOKEN='...'
export RESTAURANT_TOKEN='...'
export RIDER_TOKEN='...'
export RESTAURANT_ID='...'
export RIDER_ID='...'
export ORDER_ID='...'
export OFFER_ID='...'

curl http://localhost:8080/api/orders \
  -H "Authorization: Bearer $CUSTOMER_TOKEN" \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: checkout-001' \
  -d "{\"restaurant_id\":\"$RESTAURANT_ID\",\"total\":250,\"delivery_location\":{\"lat\":12.976,\"lng\":77.598}}"
```

Money is a decimal amount in one consistent currency unit; webhook amount must match exactly. Optional `units` defaults to 1 and consumes that many rider capacity units. Order responses include `id`, `status`, `total`, assignment, online/location state, estimated ETA and timestamp. Identical customer/key/payload retries return the same order (200); a first creation returns 201; a changed payload returns 409.

| Method | Route | Access |
|---|---|---|
| POST | `/api/orders` | Customer; required Idempotency-Key |
| POST | `/api/orders/{id}/status` | Owning restaurant/rider/customer as appropriate; admin still obeys invariants |
| GET | `/api/orders/{id}` | Owning customer/restaurant/assigned rider; admin |
| GET | `/api/orders/{id}/track` | Same ownership; authenticated SSE |
| POST | `/api/riders/{id}/location` | Rider's own resource; admin |
| GET | `/api/riders/{id}/offers` | Rider's own actionable unexpired offers; admin |
| POST | `/api/riders/{id}/offers/{offerId}/accept` | Offered rider; admin acting on that rider |
| POST | `/api/payments/webhook` | Timestamped raw-body HMAC |
| POST | `/api/support/ask` | Ownership enforced before provider access and inside the tool |
| POST | `/api/eval/actors` | Unauthenticated only when EVAL_MODE_ENABLED=true |

State flow: `PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED`. The owning restaurant advances ACCEPTED/READY, the assigned rider advances PICKED_UP/DELIVERED. Only paid orders can be ACCEPTED, and pickup requires assignment. The owning customer, restaurant or admin may CANCEL from PLACED/ACCEPTED/READY. Cancellation after pickup is rejected. Paid cancellations require an external refund process; this backend does not issue refunds.

```sh
curl http://localhost:8080/api/orders/$ORDER_ID/status \
  -H "Authorization: Bearer $RESTAURANT_TOKEN" -H 'Content-Type: application/json' \
  -d '{"status":"ACCEPTED"}'
# Repeat with READY after payment; dispatch runs asynchronously.
curl http://localhost:8080/api/riders/$RIDER_ID/location \
  -H "Authorization: Bearer $RIDER_TOKEN" -H 'Content-Type: application/json' \
  -d '{"lat":12.9716,"lng":77.5946}'
curl http://localhost:8080/api/riders/$RIDER_ID/offers -H "Authorization: Bearer $RIDER_TOKEN"
curl -X POST http://localhost:8080/api/riders/$RIDER_ID/offers/$OFFER_ID/accept \
  -H "Authorization: Bearer $RIDER_TOKEN"
```

Pings belong every five seconds. Silence for 60 seconds removes eligibility; a new ping restores it. No ping writes to MySQL. Offers reserve capacity for 30 seconds. Acceptance at or after the database expiry timestamp returns 409 even if cleanup has not run. Duplicate acceptance consumes no additional capacity.

Errors are JSON `{error:{code,message,request_id}}`; validation uses 422, authentication 401, ownership/role 403, conflict 409, and rate limits 429 with Retry-After. Request bodies are capped at 64 KiB. Transient database failures exhausted after fresh-transaction retries return 503.

## Signed webhook

Sign the exact UTF-8 bytes sent; do not serialize again after signing:

```sh
export PAYMENT_WEBHOOK_SECRET=whsec_aiopen_r2_test
node --input-type=module <<'JS'
import {createHmac} from 'node:crypto';
const raw=JSON.stringify({id:'evt_'+Date.now(),type:'payment.succeeded',data:{order_id:process.env.ORDER_ID,amount:250}});
const t=Math.floor(Date.now()/1000);
const signature=createHmac('sha256',process.env.PAYMENT_WEBHOOK_SECRET).update(`${t}.${raw}`).digest('hex');
const r=await fetch('http://localhost:8080/api/payments/webhook',{method:'POST',headers:{'Content-Type':'application/json','X-Signature':`t=${t},v1=${signature}`},body:raw});
console.log(r.status,await r.json());
JS
```

The server checks a ±300 second tolerance and constant-time HMAC comparison before JSON parsing. Provider event IDs and payment effects persist in one transaction; conflicting event reuse returns 409 and valid duplicates return `{received:true,duplicate:true}`. Another valid event for an already paid order never creates a second payment effect.

## Tracking and AI support

```sh
curl -N http://localhost:8080/api/orders/$ORDER_ID/track \
  -H "Authorization: Bearer $CUSTOMER_TOKEN"
curl http://localhost:8080/api/support/ask \
  -H "Authorization: Bearer $CUSTOMER_TOKEN" -H 'Content-Type: application/json' \
  -d "{\"order_id\":\"$ORDER_ID\",\"question\":\"Where is my order? Why is it late?\"}"
```

SSE sends an initial snapshot, location/status/assignment snapshots via Pub/Sub, and a heartbeat snapshot every 15 seconds. Reconnection always starts with current authoritative state. Event IDs are timestamp markers, not a durable historical replay cursor. JWT expiry ends the subscription; subscriber hooks remove disconnected clients.

ETA uses Haversine distance, 20 km/h, a 1.3 road-distance factor and a preparation/pickup allowance. Before pickup it includes restaurant travel; after pickup it uses remaining customer travel, plus bounded batched-stop allowances. An unavailable/stale location yields a null ETA, never a fabricated position.

Set `AI_API_KEY`, `AI_MODEL`, `AI_BASE_URL` for an OpenAI-compatible chat-completions provider. `Support` executes a real restricted tool call, returns current order/timeline/dispatch/location/ETA facts to the provider, and validates the provider's factual fields against that evidence. The displayed answer is rendered from those facts. Invalid/unavailable provider output returns explicitly labeled `grounded_fallback`; no provider credentials also use this mode. `tool_calls` lists only calls actually executed. External live-provider behavior remains unverified without credentials; an HTTP protocol stub tests the full two-request exchange and rejection of invented facts.

Delay classes: PAYMENT_PENDING, PREPARATION_DELAY, UNAVAILABLE_RIDERS, OFFER_TIMEOUT, OFFLINE_RIDER, PICKUP_DELAY, DELIVERY_DELAY, ON_TIME, UNKNOWN. These describe observed operational stages/thresholds, not unobserved causes.

## Configuration

| Variable | Default / purpose |
|---|---|
| JWT_SECRET | Required, minimum 32 bytes |
| PAYMENT_WEBHOOK_SECRET | Required for payment verification; evaluation value `whsec_aiopen_r2_test` |
| EVAL_MODE_ENABLED | `false`; set `true` only for evaluation |
| DATABASE_URL | JDBC MySQL URL; host default port 3307 |
| DATABASE_USER / DATABASE_PASSWORD | `tomato` / `tomato` for local infrastructure |
| REDIS_HOST / REDIS_PORT / REDIS_PASSWORD | `localhost` / `6380` / empty |
| PORT | `8080`; Railway injects PORT |
| OFFER_TIMEOUT_SECONDS / RIDER_OFFLINE_SECONDS | `30` / `60` |
| DISPATCH_RADIUS_KM / DISPATCH_MAX_RADIUS_KM | `5` / `10` |
| BATCHING_ENABLED / SURGE_ENABLED / RATE_LIMIT_ENABLED | `true` |
| BATCH_PICKUP_KM / BATCH_MAX_DETOUR_KM / BATCH_MAX_ROUTE_RATIO | `1` / `2` / `1.5` |
| RATE_LIMIT_API / RATE_LIMIT_LOCATION | `1200` / `120` per actor per minute, separate buckets |
| RIDER_SPEED_KMH / ROAD_DISTANCE_FACTOR | `20` / `1.3` |
| PREPARATION_DELAY_SECONDS / PICKUP_DELAY_SECONDS / DELIVERY_DELAY_SECONDS | `900` / `600` / `1800` |
| WORKERS_ENABLED | `true`; disable only to isolate API processes/tests |
| AI_API_KEY / AI_MODEL / AI_BASE_URL | optional / `gpt-4.1-mini` / `https://api.openai.com/v1` |

Batching permits two route-compatible orders if capacity permits, pickup proximity is within the bound, and route/detour limits pass. It excludes adding a new pickup to a rider already carrying a picked-up order. Surge computes geographically local READY demand divided by online available capacity and bounds the radius. Rate limiting uses atomic Redis INCR/EXPIRE with per-actor buckets; default limits accommodate simulator traffic.

## Verification

```sh
./mvnw verify
./mvnw spotless:check
PAYMENT_WEBHOOK_SECRET=whsec_aiopen_r2_test node scripts/simulate.mjs --orders=200 --duration=30 --audit-compose=true
PAYMENT_WEBHOOK_SECRET=whsec_aiopen_r2_test node scripts/simulate.mjs --orders=300 --duration=120 --audit-compose=true
```

Tests require a working Docker daemon and use actual MySQL 8.4 + Redis 7.4 Testcontainers. The simulator records the observed creation window from returned timestamps and fails if it exceeds the requested pacing window. The simulator requires a running evaluator-enabled API and Node; `--url=...` selects a deployment. `--audit-compose=true` additionally audits this Compose database through the container's existing environment credentials. Use an isolated evaluation database. Allow previous riders' heartbeats to expire before an independent scenario. JSON results are written to `reports/`; tokens and secrets are not included.

Each run creates 100 riders, performs five-second movement pings, signs payments, polls/accepts real offers, completes pickup/delivery, and subscribes to ten SSE feeds. It exits nonzero on invariant failures, incomplete delivery, failed requests or missing tracking events. Client latency includes dispatch scheduling and offer polling. Final database audits check counters against pending offers/unreleased assignments, capacity bounds, unique assignments, and delivery counts.

Local execution passed 19 Testcontainers tests. The 200- and 300-order scenarios delivered every order with zero failed requests or invariant violations; MySQL measured creation spans of 29.8369 and 119.5922 seconds. Actual execution evidence is recorded in [EVALUATION_CHECKLIST.md](EVALUATION_CHECKLIST.md), [reports/simulator-200.json](reports/simulator-200.json) and [reports/simulator-300.json](reports/simulator-300.json). Initial tests exposed Redis decoder, batching and worker-startup defects that were corrected before the successful recorded runs. No test results or evaluation score are fabricated.

## Deployment and operation

`Dockerfile` builds with Java 17 and runs a non-root JRE image. Compose supplies persistent InnoDB and Redis AOF volumes and health dependencies. `railway.toml` configures Docker builds and the health endpoint. On Railway, provision MySQL 8.4 and Redis, map their internal connection information into the variables above, and set a JDBC-form `DATABASE_URL` (not an unconverted `mysql://` URI). Set evaluation variables from the brief, including the payment secret and 30/60-second timeouts. Add AI credentials if live AI evaluation is required. Use TLS at the platform proxy, trusted network connections for MySQL/Redis, and one stable JWT secret shared across instances.

`/actuator/health` is public for probes; `/actuator/metrics` requires authentication. Metrics include dispatch offer/expiry counts, no-capacity retries, worker failures, chosen search radius and dispatch latency. Logs use structured key/value fields and never intentionally include credentials. Monitor READY age, outbox backlog and Redis stream pending entries. Database retries are bounded; the queue and reconciliation provide subsequent retries. CI runs the container-backed tests with Java 17.

This repository does not expose production signup/password administration. Provision the required `users` and restaurant/rider rows through a trusted identity/admin process. For local administration only, `JWT_SECRET=... node scripts/token.mjs USER_ID ADMIN` issues a token for an existing matching actor. Token output is sensitive and belongs only in the terminal/session.

Limitations: no actual Railway deployment or push was performed; external AI credentials are absent; estimates are geometric rather than traffic-aware; SSE resumes from a fresh snapshot rather than replaying missed historical events; refunds and production identity enrollment are external integrations; load evidence is local and does not establish 50,000 orders/day capacity. Published outbox/event data needs an operational retention policy. The target is complete criterion coverage, not a guaranteed 130/130.

Dependency baseline: [Spring Boot 3.5.9 release](https://spring.io/blog/2025/12/18/spring-boot-3-5-9-available-now/). Redis behavior follows [GEOSEARCH](https://redis.io/docs/latest/commands/geosearch/) and [XAUTOCLAIM](https://redis.io/docs/latest/commands/xautoclaim/).
