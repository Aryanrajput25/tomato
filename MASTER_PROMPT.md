# Tomato — Food Delivery Backend

Build a complete, production-oriented food delivery backend targeting all 100 mandatory evaluation points and 30 bonus points.

## 1. Workspace and reuse

Two source folders are connected:
- Existing partially implemented Node.js `tomato-backend` project.
- New GitHub repository for the final Spring Boot project.

Inspect the existing project once. Reuse compatible API contracts, algorithms, simulator scripts, test scenarios and business logic. Translate relevant backend logic into Java.

Never modify the original reference project. Implement everything inside the new repository.

The original assignment requirements take precedence over the reference implementation.

## 2. Technology stack

- Java 17, Spring Boot 3, Maven
- MySQL 8.4 LTS (InnoDB), Spring Data JPA, Flyway
- Redis GEO, Redis Streams, Redis Pub/Sub
- Spring Security, JWT, Bean Validation
- SSE for live tracking
- Spring AI or compatible AI tool-calling client
- Swagger/OpenAPI
- JUnit 5, Testcontainers with real MySQL and Redis
- Docker, Docker Compose, Railway

Use a modular monolith. No PostgreSQL, Kafka, unnecessary microservices or frontend until backend requirements are complete.

Write clean, straightforward, developer-friendly Java code. Avoid unnecessary abstractions, excessive comments, boilerplate and overengineering. Never hardcode responses, assignments, AI answers or test results.

## 3. Exact API contracts

Implement:

- POST /api/orders — Idempotency-Key header
- POST /api/orders/{id}/status
- POST /api/riders/{id}/location
- POST /api/riders/{id}/offers/{offerId}/accept
- GET /api/orders/{id}
- GET /api/orders/{id}/track — SSE
- POST /api/eval/actors
- GET /api/riders/{id}/offers
- POST /api/payments/webhook
- POST /api/support/ask

Expose Swagger UI at /docs.

Order JSON must include id, status and total.

Preserve the reference project's compatible request/response conventions for unspecified fields. Avoid introducing unnecessary mandatory fields.

### Exact evaluation hooks

POST /api/eval/actors

Request:
```json
{"riders":100,"restaurants":10,"customers":100,"near":{"lat":12.9716,"lng":77.5946},"rider_capacity":2}
```

Response:
```json
{"riders":[{"id":"...","token":"...","capacity":2}],"restaurants":[{"id":"...","token":"..."}],"customers":[{"id":"...","token":"..."}]}
```

Dynamically create persistent actors with valid JWTs and usable nearby locations. Support repeated requests. Enable unauthenticated evaluator access only when EVAL_MODE_ENABLED=true; disabled by default.

GET /api/riders/{id}/offers

Response:
```json
{"offers":[{"offer_id":"...","order_id":"..."}]}
```

Return only actionable, unexpired offers belonging to that rider.

POST /api/payments/webhook

Body:
```json
{"id":"evt_123","type":"payment.succeeded","data":{"order_id":"...","amount":250}}
```

Header:
X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256>

Signature: HMAC-SHA256(secret, "<t>.<raw body>")

Evaluation deployment secret: whsec_aiopen_r2_test

Load secrets from environment variables.

## 4. Mandatory requirements

### M1 — API and authentication (10 points)

JWT roles CUSTOMER, RESTAURANT, RIDER, ADMIN. Enforce role and resource ownership checks, JWT expiration, input validation, consistent JSON errors, appropriate HTTP status codes and OpenAPI documentation.

Customers access their own orders; restaurants manage their own orders; riders access their own locations, offers and assigned deliveries. Admin permissions must not bypass business invariants.

### M2 — Order state machine and idempotency (15 points)

PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED.

Support documented cancellation rules before pickup. Reject illegal transitions, unauthorized updates, unpaid acceptance and pickup without assignment.

Persist customer-scoped idempotency keys with request fingerprints and database uniqueness. Identical retries return the original order; conflicting payloads return 409. Concurrent requests must create exactly one order.

Use BigDecimal and MySQL DECIMAL for money.

### M3 — Rider locations (10 points)

Use Redis GEO and GEOSEARCH for efficient nearest-rider queries. Riders ping every five seconds. Maintain last-seen timestamps and heartbeat expiration.

Exclude riders silent for 60 seconds, restore eligibility on new pings and clean stale GEO entries. Do not write every ping to MySQL. Validate coordinates and ownership. Publish movement events for tracking.

### M4 — Asynchronous dispatch and concurrency (20 points)

Highest priority: 100 riders, 300 orders in two minutes, zero double assignments and zero capacity violations.

Persist READY transition and transactional outbox event atomically in MySQL. Publish asynchronously to Redis Streams using consumer groups. Never dispatch inside the HTTP request.

Find the nearest online eligible rider within a configurable radius. Reserve capacity and create a 30-second offer transactionally. On expiry, release capacity exactly once and offer to the next eligible rider. Retry when no riders are available without blocking worker threads.

MySQL is the authoritative source of truth.

Use:
- InnoDB row-level pessimistic locking.
- Consistent lock ordering across dispatch, acceptance, expiry, cancellation and delivery.
- Unique order_id constraint on finalized assignments.
- Nullable generated column with unique index, or equivalent active-offers table, to enforce one pending offer per order.
- Atomic capacity updates and CHECK constraints enforcing non-negative reserved and active counters, with reserved + active <= capacity.
- Transactional conversion of reserved capacity into active assignment.
- Exactly-once capacity release on expiry, cancellation or delivery.

Reject acceptance at or after expires_at inside the transaction, even if the expiry worker has not run. Duplicate acceptance must not consume additional capacity.

Handle concurrent workers, duplicate queue messages, acceptance/expiry races, cancellation races, MySQL deadlocks and application restarts.

Acknowledge queue messages only after database commit. Recover abandoned messages, retry transient failures in fresh transactions and reconcile stranded READY orders and unpublished outbox events.

Do not use Redis alone to guarantee assignment correctness.

### M5 — Tracking and ETA (15 points)

Implement authenticated SSE with initial snapshot, rider coordinates, order status, rider ID, online state, ETA and timestamp.

Publish assignment, status and location updates after relevant commits. Use Redis Pub/Sub for cross-instance tracking. Handle heartbeats, disconnections, reconnection and subscriber cleanup.

Calculate ETA using Haversine distance, configurable speed and road-distance adjustment. Before pickup include restaurant travel; after pickup use remaining customer distance. Account for batched stops. Recalculate on location updates and explicitly handle stale or unavailable locations.

### M6 — Payments (10 points)

Verify HMAC-SHA256 against the original raw request body using constant-time comparison. Validate timestamps with a 300-second tolerance, event type, order ID and amount.

Persist unique provider event IDs and payment effects transactionally. Reject forged signatures, stale replays and conflicting event ID reuse. Valid duplicate deliveries must never repeat payment effects.

Only paid orders may transition to ACCEPTED.

### M7 — AI support (10 points)

Use actual AI tool calling for "where is my order?" and "why is it late?"

Provide restricted read-only tools querying real MySQL and Redis data for order status, timeline, rider location, ETA, dispatch status and delay reason.

Enforce ownership inside tools. Validate factual answers against tool results. Never invent statuses, locations, ETAs or delay reasons.

Implement deterministic operational delay classification covering payment pending, preparation delay, unavailable riders, offer timeout, offline rider, pickup delay, delivery delay, on-time and unknown.

Provide an explicitly identified grounded fallback when the AI provider is unavailable. Do not pretend fallback responses are AI tool calls.

## 5. Bonus features (+30 points)

Implement after mandatory requirements pass:

- Route-aware batching: two compatible orders on one rider, considering pickup proximity, delivery route, detour and remaining capacity. Preserve concurrency guarantees and update ETA accordingly.
- Surge-aware dispatch: use geographic demand-to-available-capacity ratios to adjust bounded search radius or prioritize older READY orders.
- Redis-backed atomic rate limiting: configurable actor-scoped limits, HTTP 429 and Retry-After. Do not block legitimate simulator traffic.

All bonus features must be functional and tested.

## 6. Database and engineering

Use Flyway-managed MySQL migrations with foreign keys, unique constraints, generated columns where necessary, capacity CHECK constraints, appropriate indexes, UTC timestamps and DECIMAL monetary values.

Include users, restaurants, riders, orders, status history, idempotency records, offers, assignments, payments, webhook events and outbox events.

Use MySQL-compatible SQL only. Hibernate schema validation in deployment. No H2 as proof of concurrency correctness.

Add practical health checks, structured logs and dispatch metrics. Never log credentials.

## 7. Testing and simulator

Use JUnit 5 and Testcontainers with actual MySQL and Redis.

Test:
- Authentication and resource ownership.
- Legal/illegal order transitions and unpaid acceptance.
- Concurrent order idempotency.
- Nearest rider and offline detection.
- Multiple workers dispatching one order.
- Multiple orders competing for one rider.
- Capacity-one and capacity-two invariants.
- Duplicate acceptance and queue messages.
- Late acceptance and acceptance/expiry/cancellation races.
- Exactly-once capacity release.
- Worker recovery and database constraints.
- Valid, forged, stale, modified and replayed payment webhooks.
- SSE snapshot, movement, status and ETA updates.
- AI tool calling, authorization, delay classification and provider failure.
- All three bonus features.

Use genuine simultaneous requests with synchronization barriers. Assert database invariants, not just HTTP responses.

Reuse or adapt the existing simulator. Run both:
1. 200 orders and 100 moving riders.
2. 300 orders and 100 riders in two minutes.

Use actual APIs, signed payments, five-second pings, offer acceptance, pickup, delivery and SSE subscriptions.

Simulate completed deliveries to release capacity. Report actual assignment counts, capacity violations, duplicate assignments, failed requests, dispatch latency percentiles and tracking events.

Fail the simulator on critical invariant violations. Never fabricate results.

## 8. Deployment and documentation

Provide Dockerfile, Docker Compose, MySQL, Redis, health checks, persistent volumes, .env.example, .gitignore, Maven Wrapper, CI and Railway-compatible configuration.

Configure evaluation deployment:
- EVAL_MODE_ENABLED=true
- PAYMENT_WEBHOOK_SECRET=whsec_aiopen_r2_test
- OFFER_TIMEOUT_SECONDS=30
- RIDER_OFFLINE_SECONDS=60

Use environment variables for database, Redis, JWT and AI credentials. Support deployment PORT. Never commit private credentials.

README must include architecture, database design, setup, API examples, signed webhook example, SSE example, simulator commands, actual test results, deployment instructions and limitations.

Create WALKTHROUGH.md explaining the actual implementation, particularly:
- How double assignment is prevented.
- What happens when acceptance occurs after timeout.
- How rider location writes scale.
- Capacity locking, idempotency, outbox, payment replay protection, ETA and AI grounding.

Reference actual classes, methods and tests.

GitHub repository must be public and created after the brief unlocks. Ask before pushing or deploying.

## 9. Token-efficient execution

Create concise persistent files:
- AGENTS.md — engineering rules.
- IMPLEMENTATION_PLAN.md — phase progress.
- EVALUATION_CHECKLIST.md — requirements, tests and verification evidence.

Inspect the reference project once and record reusable components. Avoid repeatedly reading the entire repository. Read only relevant files for each task. Make targeted changes rather than regenerating complete files.

Implement in phases:
1. Setup, MySQL, Redis, auth and evaluation hooks.
2. Orders, state machine, idempotency and payments.
3. Rider locations and offline detection.
4. Durable dispatch, capacity, expiry and concurrency.
5. SSE and ETA.
6. AI support.
7. Integration tests and simulator.
8. Bonus features.
9. Regression review, deployment and documentation.

Compile and run relevant tests after each phase. Fix failures before proceeding. Update persistent progress files. Continue automatically unless genuinely blocked.

Keep chat responses concise. Do not repeatedly explain architecture or print complete source files in chat.

## 10. Final acceptance

Audit every original evaluation criterion:
- API/auth: 10
- State/idempotency: 15
- Locations: 10
- Dispatch: 20
- Tracking/ETA: 15
- Payments: 10
- AI support: 10
- Engineering: 10
- Bonus: 30

Target 130/130, but never claim guaranteed marks.

Verify exact evaluation contracts, concurrency invariants, real AI tool calls, Docker startup and actual simulator results.

Mark requirements VERIFIED only with supporting evidence. Clearly report missing credentials, unverified deployment, failed tests or remaining limitations.

Begin implementation immediately. Do not stop after planning. Preserve the reference project and build the complete Spring Boot + MySQL backend in the new repository.