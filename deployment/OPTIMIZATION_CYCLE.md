# One targeted Render optimization cycle — 27 December 2026

The existing Free Render web/PostgreSQL, Upstash TomatoEval and Groq configuration are retained. No paid resource or migration is authorized. This document distinguishes diagnostic reproductions from the original incomplete attempt.

## Identified failure stages

The earlier seven-minute attempt emitted no report, so its exact final request cannot be reconstructed. A diagnostic preload now records sanitized route/status/timing aggregates without changing requests, concurrency, deadlines or the evaluator. The original evaluator remains unchanged.

On the sleeping service, `POST /api/eval/actors` hit the original 20-second deadline. Render subsequently logged a 126.696-second Spring startup. A separate warm diagnostic completed all ten actor requests (p95 10.564 seconds), then rider location calls hit 20 seconds and HTTP 502 spread to offer polling and order creation. The application startup logs show a restart during that diagnostic. Sampled CPU reached its 0.15-core limit; memory samples alone do not establish an OOM, and the platform event query returned no failure reason. Do not conflate this reproduction with a known request history for the original incomplete run.

## Profile and bounded fixes

Local Java Flight Recorder profiling of the deployed source at one CPU and 512 MiB recorded **4,902 Redis listener thread starts** during one unchanged, successful 300-order evaluation. Native blocking samples are excluded from Java CPU frame rankings. The private raw recording is not committed; sanitized summaries are in `reports/profile-before-jfr-summary.json`.

- Redis listeners now use two workers, one subscription thread and a bounded queue with caller backpressure rather than creating a thread per event. Events are not deliberately dropped.
- Outbox publishing locks up to 50 events per transaction and marks the batch published after delivery. Durable at-least-once semantics and `FOR UPDATE SKIP LOCKED` remain. Full batches retain the active 100 ms cadence.
- Empty outbox polling falls from ten queries per second to one under the Render profile. Successful commits wake the publisher; rolled-back events do not. Maintenance/expiry cadence remains 500 ms, and stream recovery remains enabled.
- Actor provisioning batches initial Redis heartbeat/GEO updates while retaining every heartbeat TTL, original coordinate and movement notification. SQL batching and JWT issuance remain intact.
- Public `/` returns constant links to Swagger and health. Protected routes remain authenticated.
- Bounded, opt-in stage counters log elapsed time and calling-thread CPU for JWT, BCrypt, SQL, Redis, provisioning and dispatch workers. These nested values must not be summed as independent CPU totals; Lettuce event-loop/JIT/GC CPU is outside calling-thread values. No SQL text, IDs, credentials or request bodies are logged. Profiling is enabled only in the Render-free profile and can be disabled with `PERFORMANCE_LOG_ENABLED=false`.

Evaluation actors have no password hash and never invoke BCrypt. Real registration/login, dummy checks and bootstrap retain BCrypt cost **12**, password validation and timing-safe unknown-account checks. Every authenticated API request retains its fresh SQL identity/role check and atomic Redis rate limiter; there is no authorization cache.

## Verification

Both default and Render-free profiles passed **34 tests**: all 31 original tests plus three targeted regressions for public-route isolation, batched heartbeat/password isolation, and durable outbox batching/commit-only wakeups. See `reports/optimization-cycle-tests.json`.

Constrained local profiling and the single post-fix public evaluation are recorded separately below when complete. No deployment readiness is claimed by this preliminary audit.
