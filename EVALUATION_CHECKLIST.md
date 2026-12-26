# Evaluation evidence

Target: all mandatory and bonus criteria; no guaranteed mark. VERIFIED means the stated local evidence was executed, not production certification.

| Criterion | Local evidence | Status |
|---|---|---|
| M1 auth/roles/validation/errors | Registration/login BCrypt tests, duplicate/escalation checks, JWT expiry/missing-expiry/forgery, ownership, 400/401/403/409/415/422, typed OpenAPI | VERIFIED |
| M2 state/idempotency/money | Simultaneous HTTP idempotency, conflicting fingerprints, paid acceptance, assignment-required pickup, cancellation rules, MySQL DECIMAL/uniqueness | VERIFIED |
| M3 GEO/online state | GEOSEARCH + batched heartbeat multiGet, timestamp/TTL checks and cleanup, five-second scattered movement; normal ingestion one fresh SQL read, no SQL writes | VERIFIED |
| M4 async dispatch/concurrency/recovery | READY + outbox transaction, Streams groups/ack/recovery, order/rider/offer locks, generated unique pending offers, assignment PK, capacity CHECK; races/expiry/late rejection/capacity restoration tests | VERIFIED |
| M5 SSE/ETA | Authenticated initial snapshot, movement/status updates, heartbeat, ownership and stale-state tests; local Docker lifecycle and simulator events | VERIFIED locally; public proxy pending |
| M6 payments | Raw UTF-8 bytes, constant-time HMAC, ±300 s timestamps, amount/event checks, replay/conflict and concurrent payment tests; signed simulator payments | VERIFIED |
| M7 grounded AI | Live Groq tool exchange, real assigned location/ETA/status and payment-pending facts; six provider response IDs; unauthorized access 403; stub factual-rejection/failure tests | VERIFIED locally with real provider |
| Engineering | Real MySQL 8.4 + Redis 7.4 Testcontainers, Flyway/Hibernate validation, Wrapper, formatting, Docker build/health, CI command, docs | VERIFIED locally; corrected-source remote CI passed |
| Route-aware batching | Compatible/incompatible pickup routes, detour, capacity-two concurrency and release, ETA allowances | VERIFIED locally |
| Surge | Bounded radius, disablement, 100-rider calculation uses two SQL queries rather than N+1 | VERIFIED locally |
| Redis rate limiting | Atomic actor counters, separate location bucket, 429 + Retry-After under genuine configured exhaustion; evaluation API limit 6000 | VERIFIED locally |
| Admin operations | Bootstrap safeguards, bounded keyset delay pagination, shared classifier, admin 200/customer 403/unauthenticated 401 | VERIFIED |

## Regression

`./mvnw spotless:apply`, followed by `./mvnw spotless:check verify`: **27 tests; 0 failures; 0 errors; 0 skipped**. Suite time 52.05 seconds on this run. See `reports/tests.json` and generated `target/surefire-reports/`.

Additional JDBC-spy evidence verifies one fresh authentication/rider query and zero writes for own-rider ingestion without local SSE subscribers; changing the persisted actor role immediately rejects an old-role token. With subscribers, assignment and ETA reads remain intentionally fresh. The surge regression verifies two aggregate queries with 100 online riders. Capacity-restoration testing runs ten initially stranded orders all the way to DELIVERED and zero load.

## Independently measured scattered load

Five concurrent creation flows; ten restaurant sites spanning approximately 5 km; scattered customer destinations; 100 riders moving every five seconds. Each run deliberately withholds one offer, attempts late acceptance (409), verifies expiry and reassignment, and completes pickup/delivery.

| Run | Created / assigned / delivered | Actual creation span | p50 / p95 / p99 dispatch | Dispatch events | SSE events |
|---|---|---:|---|---:|---:|
| Original commit, 300 orders / 120 s | 300 / 300 / 300 | 117.845 s | 933 / 3451 / 4494 ms | 515 | 168 |
| Corrected, 300 orders / 120 s | 300 / 300 / 300 | 118.004 s | 551 / 884 / 1007 ms | 301 | 172 |
| Corrected, 200 orders / 30 s | 200 / 200 / 200 | 29.204 s | 531 / 919 / 986 ms | 201 | 119 |

All three runs: zero failed requests, double assignments, capacity violations, counter mismatches, or successful late acceptances. Each has one expected expired offer and one rejected late request, followed by assignment to another rider. Corrected event counts are exactly one initial event per order plus the deliberate expiry retry. Final corrected runtimes including setup/drain were 124.730 and 36.205 seconds.

The reviewer's 79-second/3,733-event baseline was **not reproduced**. These are independent local single-run observations, not controlled production benchmarking. An overlapping corrected-client attempt was discarded; the reported runs use separate MySQL databases and Redis namespaces. Historical earlier concentrated results remain labeled in their original reports and are not substituted for this audit.

Evidence: `reports/baseline-scattered-300.json`, `reports/corrected-scattered-300.json`, `reports/corrected-scattered-200.json`, `reports/dispatch-comparison.json`.

## AI and container verification

`reports/live-ai.json`: actual Groq `openai/gpt-oss-120b` exchange through `/api/support/ask`, three questions/six successful provider responses and authorized tool execution. Latest rider coordinates are present in the answer and structured result. Real-provider facts are checked before rendering; invalid/provider-unavailable behavior remains covered by the stub suite. No key or actor JWT is included in public reports.

`reports/docker-smoke.json`: final image health UP, all 13 API paths (ten evaluator contracts plus auth and ops), paid order lifecycle to DELIVERED and actual AI tool mode. `reports/docker-ops.json`: real bootstrap admin login, public customer registration, PAYMENT_PENDING classification, admin 200 / customer 403 / unauthenticated 401. App/MySQL/Redis Compose health checks passed; evaluation API limit/timeouts checked as 6000/30/60.

## CI, deployment and provenance limits

The existing base-commit GitHub Actions run is verified successful at `reports/ci.json`; it does not verify these unpushed corrections. The final configured CI command passes locally. GitHub and Railway are connected; final push, new-commit CI and a separate Tomato deployment await the user's explicitly required approval. Deployment steps, secret references and remaining public health/docs/SSE/AI/bonus checks are in `deployment/RAILWAY.md`. No public Tomato backend URL is claimed.

The earlier Node.js reference supplied compatible contracts, state rules, Haversine logic and test scenarios; its persistence/dispatch were replaced. Confirm assignment rules permit reference reuse and AI assistance. Brief-unlock timing is not independently established. Current public documentation is sanitized; originals/patch are preserved in ignored local storage. Commit history, including initial documentation, is retained rather than rewritten.

Other limits: geometric travel ETA (not traffic), fresh-snapshot SSE reconnection rather than historical replay, no automatic refunds, trusted restaurant/rider onboarding, operational retention policy still needed. Host-crash/partition injection is not exhaustive; no evidence establishes 50,000 daily orders in production.
