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


## Executed post-fix measurements

Source `d83c050638466e08aa698c7f27f6b66b2dba4ce7` deployed as `dep-dco8pe7lk1mc73e55nsg`. It became live at 04:00:36Z on 27 December; Spring startup was 125.099 seconds. [GitHub Actions](https://github.com/Aryanrajput25/tomato/actions/runs/52053650366) passed both 34-test profiles.

The extended public smoke passed health/readiness, Swagger/OpenAPI, signed/unsigned payments, role/ownership checks, dispatch and seven SSE snapshots. Public registration, login, wrong-password rejection, forged-JWT rejection and the new landing page passed. The genuine Groq suite produced six provider responses and rejected cross-customer support access with 403.

The unchanged original smoke failed a pickup with 403: it selects `offers[0]` without matching its created order. Existing READY work can supply an offer for another order; picking up the unassigned smoke order is correctly forbidden. The evaluator and original smoke were preserved. No old orders were deleted to conceal queue contamination. This test failure is recorded separately from the matching-order extended smoke pass.

The local final image at **one CPU / 512 MiB**, with a fresh isolated database/Redis logical database and JFR enabled, delivered **300/300**, zero failed requests, a **116.519-second creation window**, dispatch p50/p95/p99 **597/2487/4700 ms**, 141 SSE events and the required late rejection/reassignment. Direct local SQL found zero capacity, counter or duplicate-assignment violations. Cold readiness was **12.986 seconds**, with no CPU boost. Sampled application CPU averaged **0.6999 cores** after readiness; peak memory was **494.65 MiB**, including JFR overhead. A separate 0.5-CPU diagnostic already missed the creation deadline and was terminated; it is not represented as a completed evaluation.

This establishes **one CPU / 512 MiB as the smallest tested passing local allocation**, not the mathematical minimum or a verified Render paid-plan result. Recommend **one CPU / 1 GiB** for memory headroom and repeat the unchanged cloud evaluation before submission. External TLS/networking and existing backlog differ from the isolated local proof. No hosting upgrade was made.

The cloud profile found all three Hikari connections busy and **24 waiters**, a cumulative mean acquisition wait of **406 ms**, and a sampled maximum of **4.10 seconds**. PostgreSQL CPU was approximately **0.02 cores**. JVM live threads were **57**, with 28 GC pauses totaling 2.579 seconds at the snapshot. The bottleneck is saturated web CPU with connection-pool queueing; those observations do not separate every millisecond of SQL/network/client scheduling time. Redis provider latency statistics were all zero/unavailable and are not treated as zero actual latency. Existing Upstash remained Free, TLS enabled and auto-upgrade off, well within its reported request quota before this attempt.

Background activity has two distinct causes: the previously excessive empty outbox polling, now bounded to one query per second with commit wakeup, and legitimate maintenance of READY orders left by earlier interrupted runs. The latter still performs GEO/SQL dispatch work when no eligible rider exists; it must not be described as an empty idle service. Redis stream recovery, 60-second online eligibility and expiry reconciliation remain enabled. Real BCrypt login CPU was approximately **269 ms per check** in the cloud snapshot; no BCrypt checks occur in the 300-order evaluator. JWT validation and fresh SQL authorization were preserved.


## Final unchanged Render evaluation: timing failure

The original `scripts/simulate.mjs` completed, exit code **1**, after **575.780 seconds**. The command retained 300 orders, 100 newly provisioned riders, a 120-second creation requirement, five concurrent creation flows, five-second movement targets, ten SSE subscriptions, signed payments, original 20-second request deadlines and real expiry/reassignment. Diagnostic tracing did not modify workload or deadlines.

| Observed result | Value |
|---|---:|
| Created / delivered evaluation orders | 300 / 300 |
| Creation window | **543.509 seconds; FAIL versus 120** |
| Failed requests | 0 |
| API-observed critical violations | 0 |
| Dispatch p50 / p95 / p99 | 10,893 / 19,889 / 24,545 ms |
| SSE events | 327 |
| Late rejection / held-offer reassignment | 1 / true |
| Assignments observed | 306, including six older queued orders |
| Direct cloud SQL invariant audit | Not performed; database external access stays disabled |

The post-fix failure is now identified precisely: **the order-creation processing window exceeds the evaluator deadline**, rather than an unidentified hung request. Actor provisioning no longer timed out (p95 approximately 1.832 seconds), and no transport timeout occurred during this full run. Web CPU saturation and Hikari queueing limit throughput across the sequential create → payment → ACCEPTED → READY flow, amid unchanged rider polling and movement traffic. The snapshots identify those bottlenecks without claiming every wait is exclusively CPU rather than pool/network scheduling. There were no worker errors or application restarts in the queried pre-termination load logs.

Evidence: `reports/render-cycle-300.json`, `reports/render-cycle-load-trace.json`, `reports/render-cycle-verification.json`, `reports/render-cycle-stage-profile.json`, `reports/render-cycle-midload-metrics.json`. Zero API-observed violations is **not** a completed cloud SQL counter audit. The separate local database audit did execute.

The required creation window was missed by a factor of **4.529**. A rough CPU-scaling estimate is 0.15 × 4.529 ≈ **0.679 cores**, consistent with the independently observed 0.6999-core local demand. This is an estimate, not a cloud capacity guarantee. The smallest tested passing allocation remains **one CPU / 512 MiB** locally; recommend **one CPU / 1 GiB** with fresh cloud verification before submission. No paid resource was created, upgraded or enabled. The single optimization cycle is complete; **Render Free is not evaluation-ready**.

Final load telemetry sampled a maximum of **0.15/0.15 web CPU cores** and **399,298,560 bytes (380.80 MiB)** of web memory. Native PostgreSQL peaked at **0.03484065 cores**, about **52.27 MiB** of memory, and three active connections. These are sampled values, not instantaneous maxima. The single web instance remained `srv-dcnvmbkipgvc73drvt60-sdm2x` throughout the recorded stage snapshots. See `reports/render-cycle-web-metrics.json` and `reports/render-cycle-postgres-metrics.json`.


## Public recovery and final status

After allowing the completed workload's riders to go offline, the **unchanged original smoke passed**, including its order lifecycle and live `ai_tool_call`. This supports the diagnosis of pre-load queue interference in its earlier failure. Landing, Swagger, full dependency health and readiness returned HTTP 200; dependency health was UP in 385 ms. The final original smoke ran after the finite load, without weakening ownership checks or deleting older work.

A post-load telemetry sample fell to **0.010846933 CPU cores**, versus saturation during load. This short recovery sample is not an isolated empty-database idle-capacity certification; ongoing maintenance and warm-up state differ from the earlier baseline. Empty-poll query reduction is directly covered by the regression. The one optimization cycle is complete: public functional behavior is verified, but the mandatory timing requirement still fails. No additional optimization, resource upgrade or deployment was attempted.

In the final 30-second idle stage interval, counters showed **30 outbox polls, 60 maintenance passes and zero GEO nearest searches**: one outbox poll per second and the unchanged two maintenance passes per second. There were 150 SQL queries across those jobs. Thus the empty-poll reduction was observed on Render, while legitimate maintenance remains active.

The local 0.5-CPU thread dump also measured **17.273 seconds of cumulative C1/C2 compiler CPU** at 103.2 seconds process elapsed. This demonstrates additional JIT pressure on a small CPU allocation; it is not presented as the exclusive cause. See `reports/profile-jit-snapshot.json`.
