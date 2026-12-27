> Current target: PostgreSQL 17 (user-approved migration). Older measured reports remain historical; see deployment/POSTGRESQL_MIGRATION.md for current executed evidence.

# Evaluation evidence

Target: all mandatory and bonus criteria; no guaranteed mark. VERIFIED means the stated local evidence was executed, not production certification.

| Criterion | Local evidence | Status |
|---|---|---|
| M1 auth/roles/validation/errors | Registration/login BCrypt tests, duplicate/escalation checks, JWT expiry/missing-expiry/forgery, ownership, 400/401/403/409/415/422, typed OpenAPI | VERIFIED |
| M2 state/idempotency/money | Simultaneous HTTP idempotency, conflicting fingerprints, paid acceptance, assignment-required pickup, cancellation rules, PostgreSQL DECIMAL/uniqueness | VERIFIED |
| M3 GEO/online state | GEOSEARCH + batched heartbeat multiGet, timestamp/TTL checks and cleanup, five-second scattered movement; normal ingestion one fresh SQL read, no SQL writes | VERIFIED |
| M4 async dispatch/concurrency/recovery | READY + outbox transaction, Streams groups/ack/recovery, order/rider/offer locks, generated unique pending offers, assignment PK, capacity CHECK; races/expiry/late rejection/capacity restoration tests | VERIFIED |
| M5 SSE/ETA | Authenticated initial snapshot, movement/status updates, heartbeat, ownership and stale-state tests; local Docker lifecycle and simulator events | VERIFIED locally and public smoke; full cloud workload incomplete |
| M6 payments | Raw UTF-8 bytes, constant-time HMAC, ±300 s timestamps, amount/event checks, replay/conflict and concurrent payment tests; signed simulator payments | VERIFIED |
| M7 grounded AI | Live Groq tool exchange, real assigned location/ETA/status and payment-pending facts; six provider response IDs; unauthorized access 403; stub factual-rejection/failure tests | VERIFIED locally with real provider |
| Engineering | Real PostgreSQL 17 + Redis 7.4 Testcontainers, Flyway/Hibernate validation, Wrapper, formatting, Docker build/health, CI command, docs | VERIFIED locally and remote CI (both profiles) |
| Route-aware batching | Compatible/incompatible pickup routes, detour, capacity-two concurrency and release, ETA allowances | VERIFIED locally |
| Surge | Bounded radius, disablement, 100-rider calculation uses two SQL queries rather than N+1 | VERIFIED locally |
| Redis rate limiting | Atomic actor counters, separate location bucket, 429 + Retry-After under genuine configured exhaustion; evaluation API limit 6000 | VERIFIED locally |
| Admin operations | Bootstrap safeguards, bounded keyset delay pagination, shared classifier, admin 200/customer 403/unauthenticated 401 | VERIFIED |

## Current PostgreSQL verification

The one-cycle optimization preserves all 31 tests and adds 3 regressions: **34 passing tests in both profiles**, also green in [GitHub Actions](https://github.com/Aryanrajput25/tomato/actions/runs/52053650366). The final image delivered 300/300 locally at one CPU/512 MiB, with a 116.519-second creation window and a separate direct SQL invariant audit. Current public performance limitations and original-smoke queue contamination are recorded in [the optimization audit](deployment/OPTIMIZATION_CYCLE.md). Local passes do not certify Render Free.

All 29 original tests plus 2 PostgreSQL locking/constraint regressions pass in both default and Render-free profiles (31 tests each, 0 failures/errors/skips). Evidence: [integration](reports/postgres-integration.json).

The 512 MB PostgreSQL300-order run delivered300/300,0 failed requests/invariant violations,117.946-second creation window,456/791/1116ms dispatch p50/p95/p99,167 SSE events and a real late 409/reassignment. Evidence: [load](reports/postgres-300-300.json), [resources](reports/postgres-300-resources.json).

Genuine Groq tool calling was rerun against PostgreSQL:6 provider responses, grounded assigned rider coordinates/ETA/payment state and unauthorized403. Evidence: [AI](reports/postgres-live-ai.json). This does not establish public proxy or Upstash TCP/PubSub behavior.

The original MySQL reports remain historical. Final extracted-Docker 200/300-order reruns also passed; strict 0.1-CPU results are recorded in [migration audit](deployment/POSTGRESQL_MIGRATION.md). Current PostgreSQL [remote CI passed both profiles](https://github.com/Aryanrajput25/tomato/actions/runs/51979761539). Strict 0.1-CPU cold startup failed its 900-second deadline; the final extracted image also timed out at actor provisioning after explicitly labeled boosted warm-up and restoration to 0.1 CPU. The approved Free deployment is live and both public smoke suites passed, including genuine Groq tool calling, signed payments and SSE. The unchanged 300-order attempt did not complete within 420 seconds and emitted no final report; actual web CPU reached 0.15/0.15 cores. Cloud SQL invariant readback remains unverified because external SQL access stays disabled. **Not Render Free evaluation-ready.** Further workload/optimization stopped; no paid resources were activated. See [actual Render experiment](deployment/RENDER_EXPERIMENT.md).

Final one-cycle cloud result: 300/300 delivered, zero failed requests, 327 SSE events and real expiry/reassignment, but **543.509-second creation window versus 120 required (FAIL)**. Cloud SQL readback remains unavailable; zero API-observed violations must not be labeled a cloud DB audit. See [full report](reports/render-cycle-300.json).
