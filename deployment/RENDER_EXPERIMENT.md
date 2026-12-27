# Render Free deployment experiment — 26 December 2026

Historical first experiment. The subsequent single optimization cycle deployed source `d83c050`; see [current measurements](OPTIMIZATION_CYCLE.md).

**Deployed, but not evaluation-ready.** Both smoke suites passed; the unchanged full workload did not finish within the bounded observation period. The application source is commit `a6225f0e1781de9275872a33b6395a8e1c440d48` on `codex/postgresql-migration`. The MySQL backup branch remains preserved on GitHub. GitHub Actions passed both default and Render-free PostgreSQL test profiles.

- API: https://tomato-backend-0fg9.onrender.com
- Swagger: https://tomato-backend-0fg9.onrender.com/docs
- Repository: https://github.com/Aryanrajput25/tomato/tree/codex/postgresql-migration
- CI: https://github.com/Aryanrajput25/tomato/actions/runs/51979761539

## Resources and configuration

The user applied the configuration privately in Aryan's workspace. Actual resources are Free web `srv-dcnvmbkipgvc73drvt60` and native Free PostgreSQL 17 `dpg-dcnvlmkipgvc73dru1gg-a`, both Frankfurt. Existing Upstash TomatoEval remains Free with auto-upgrade off; no extra Redis database was created. Secret values were not retrieved or printed.

The Dashboard-created Blueprint is `exs-dcnvf3cipgvc73dr9gcg`. Its source branch is `main`, while the web service explicitly deploys `codex/postgresql-migration`. Automatic Blueprint syncing was disabled; web auto-deploy was already off. The earlier MCP-created plan remains unapplied and must not be applied to create duplicates.

The service runs the existing `render-free` profile, UTC PostgreSQL sessions, READ COMMITTED, three SQL connections, 256MB heap and existing memory/Redis polling optimizations. Flyway connected to native PostgreSQL 17.12, validated and applied both migrations. No application logic, security checks, request deadlines or evaluator workload was changed for this experiment.

## Startup and smoke observations

Deploy `dep-dcnvmbsipgvc73drvv00` became live at 2026-12-26T17:40:22.548428Z (23:10:22 IST). Build/rollout elapsed 214.556 seconds; Spring reported 122.402 seconds startup and 126.902 seconds process elapsed. Public probes timed out before readiness; the first successful response arrived around routing becoming live. These observations do not establish an idle-resume time.

Both smoke suites passed. `scripts/smoke.mjs` was unchanged, retaining 15-second HTTP deadlines and its 10-second offer wait. `scripts/render-smoke.mjs` additionally verified ownership/role denials, rejected an unsigned webhook, accepted a signed webhook, completed the order lifecycle, and received rider position/ETA and delivered status over SSE.

| Extended smoke observation | Time |
|---|---:|
| Full dependency health |2687ms|
| Readiness |251ms|
| Swagger HTML |1078ms|
| First OpenAPI JSON generation |12755ms|
| Actor request: 2 riders, 1 restaurant, 2 customers |3031ms|
| Offer observed after READY |1901ms|
| Extended smoke total |28.19s|
| Original smoke total |9.431s|

The five-actor provisioning request took 3.031 seconds. Six SSE snapshots were observed. The original smoke returned `ai_tool_call` against the live provider. Comprehensive post-deployment AI cases are separate from that smoke result.

Evidence: `reports/render-public-smoke.json`, `reports/render-original-smoke.json`, `reports/render-smoke-summary.json`, `reports/render-readiness-probes.json`.

## Full evaluation

The original simulator was invoked unchanged for 300 orders, 100 riders, 120-second creation pacing, five concurrent creation flows, signed payments, five-second movement, real expiry/reassignment and ten SSE subscriptions. Smoke-test heartbeats were allowed to expire before starting. The original 20-second per-request timeout was retained. It started at 17:44:25Z and did not complete within the 420-second orchestration deadline, ending at 17:51:25Z. This deadline bounds the observation; it does not replace the required 120-second creation window. The simulator emitted no standard report. Completed-order counts, creation duration, dispatch percentiles and full SSE coverage are unknown. The attempt failed verification; no further workloads or optimization were attempted. See `reports/render-300-attempt.json`.

## Limits and audit scope

Render telemetry reports a 0.15-core web CPU limit and 536,870,900-byte memory limit for this instance. The local strict 0.1-CPU trial is a different environment and is not substituted for these actual Render measurements. During this attempt, web CPU reached 0.15 cores (100% of the reported limit); sampled memory peaked at 402,071,550 bytes (383.45 MiB). Database CPU peaked at 0.0278572 cores, with three connections. These observations identify web CPU saturation, but do not establish an exclusive root cause or the unfinished request. No OOM/restart was observed in the sampled instance telemetry. HTTP percentile telemetry was unavailable (empty series), so client measurements are used.

Direct SQL invariant readback through the Render connector was blocked by the database's empty external allowlist. That restriction was preserved. API-observed invariant results must not be represented as a completed cloud SQL counter/assignment audit. Physical SQL constraints and concurrency were tested locally, and the exact source migrations applied on Render.

After stopping the client, full dependency health returned UP in 753 ms and readiness returned UP in 306 ms. Filtered application errors began after termination and reported `AsyncRequestNotUsableException`; they do not identify the unfinished benchmark request. See `reports/render-post-load-health.json`, `reports/render-load-log-summary.json`, `reports/render-web-metrics.json` and `reports/render-postgres-metrics.json`. No further workload was run.

Native Free PostgreSQL expires 25 January 2027 at 17:35:23Z (23:05:23 IST), has 1 GB storage and no managed backups. Free web services can sleep after 15 minutes without inbound traffic; asynchronous dispatch pauses while asleep. No paid plan, card entry or new Redis resource was used by the agent.
