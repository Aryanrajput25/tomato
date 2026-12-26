# PostgreSQL migration audit

The project now targets PostgreSQL 17, Render Free Spring Boot, native Free Render PostgreSQL, existing Upstash TomatoEval and existing Groq configuration. Filess is retired. This document records the pre-deployment local audit. Subsequently, both branches were pushed and the approved Free experiment deployed; see [actual Render results](RENDER_EXPERIMENT.md). No paid plan was activated.

## Recovery

The complete pre-migration source and preparation snapshot is on `codex/backup-mysql-before-postgres`, commit `7a72073`. Work is on `codex/postgresql-migration`. Original MySQL containers/data volumes and the read-only reference were not modified. This migration creates a fresh PostgreSQL schema; existing MySQL rows were not transferred. Never copy MySQL Flyway history into PostgreSQL or use these rewritten migrations against an old database. Recover the old runtime through a separate backup-branch checkout; avoid `docker compose down -v`.

## Changes and preserved guarantees

Runtime/Flyway dependencies, schema, native SQL, Compose, Testcontainers, simulator database audits, provider preflight, CI and hosting configuration use PostgreSQL. PostgreSQL 17.12 was observed locally. No extensions or superuser-only schema operations are required.

- Foreign keys, DECIMAL money, capacity CHECKs, assignment primary key, stored-generated unique pending-order key and durable idempotency keys remain database-enforced. Request keys use case-sensitive `C` collation. Email uniqueness uses `lower(email)` with matching lookups; bootstrap uses `ON CONFLICT DO NOTHING` and never overwrites passwords or escalates accounts.
- Transactions retain UTC, READ COMMITTED, order→rider→offer lock order and fresh-transaction conflict retries. `FOR NO KEY UPDATE` serializes state/counter mutations while permitting foreign-key KEY SHARE checks. Outbox claims retain `FOR UPDATE SKIP LOCKED`.
- Timestamps use microsecond `timestamptz`. Expiry checks use `clock_timestamp()` after locking, avoiding PostgreSQL transaction-start timestamps that could accept an offer expiring during lock waits. A new regression tests that race; another verifies actual constraints, isolation, UTC, case-insensitive uniqueness and SKIP LOCKED.
- JWT/ownership checks, BCrypt cost12, signed raw-byte payment verification, API/error contracts, rate limits, asynchronous outbox/Streams dispatch, recovery, SSE/ETA, location Lua, route-aware batching, surge, admin operations and genuine AI tools remain intact. No evaluator timeout or workload was relaxed.

The existing Render-free memory settings remain: 256 MB heap, 32 MB direct memory, 48 MB code cache, 512 KB stacks, 32 Tomcat threads and three SQL connections. Redis idle polling/recovery/physical location cleanup remain at 30 seconds with immediate same-instance outbox wakeup. READY/expiry maintenance remains 500 ms; heartbeat eligibility 60 seconds and offer expiry 30 seconds are unchanged.

Evaluator provisioning uses JDBC batches inside its original atomic transaction. The 210 simulator actors use 50 batch calls instead of 320 individual insert calls; pgJDBC batch rewriting is enabled. Tokens, constraints and initial location writes remain real. Docker now uses Spring Boot tools-mode extracted jars to avoid nested-jar loading overhead, preserving Java 17 and the non-root runtime. No insecure lazy initialization, training secrets or C1-only JVM flags were introduced.

## Executed verification

Both `./mvnw --batch-mode spotless:check verify` and the same command with `-Dspring.profiles.active=render-free` passed **31 tests each, zero failures/errors/skips**. All 29 original test methods remain plus two PostgreSQL regressions. Tests use actual PostgreSQL/Redis Testcontainers and Flyway/Hibernate validation. [Integration evidence](../reports/postgres-integration.json).

Four isolated Docker load runs passed at 512 MB, with CPU uncapped. All delivered every order, with zero failed requests/invariant violations, a real expired offer/late 409/reassignment, five-second rider movement, signed payments, SSE and database audits:

| Packaging | Orders | Creation window | Dispatch p50/p95/p99, ms | Sampled peak MiB |
|---|---:|---:|---|---:|
| Original nested jar |300|117.946 s|456/791/1116|360.32|
| Original nested jar |200|116.952 s|480/774/1601|375.14|
| Final extracted jar |300|117.899 s|487/847/2228|364.95|
| Final extracted jar |200|116.713 s|585/4050/4414|378.11|

No OOM or restart occurred. The final200-order tail latency was higher, so no general latency/throughput improvement is claimed. Each run has separate load/resource JSON in `reports/postgres-*`; [summary](../reports/postgres-migration-summary.json) indexes the observations.

Genuine Groq tool calling was rerun against the PostgreSQL application: six provider responses, grounded assigned rider location/ETA/payment state and cross-customer 403. [AI evidence](../reports/postgres-live-ai.json). It was not repeated for the packaging-only change.

The production Dockerfile builds successfully. The PostgreSQL provider helper compiles. Root `render.yaml` validates against Render's public JSON schema. Remote GitHub Actions subsequently passed both profiles: [source CI](https://github.com/Aryanrajput25/tomato/actions/runs/51979761539).

## Strict 0.1-CPU limitation: not evaluation-ready

Startup traces showed Spring class/annotation scanning, nested-jar inflation and substantial C1/C2 compilation. At319.2 seconds, main-thread CPU was 11.982 seconds, C2 compiler 9.895 seconds and C1 compiler 2.285 seconds. Extracting jars shortened the context-initialization checkpoint from 195.034 to 172.103 seconds in this single local comparison; it did not establish a successful cold-start result.

The original jar failed readiness within the 900-second strict 0.1-CPU deadline. The final extracted image remained unready after 528.554 seconds. For a separate warm diagnostic, its local CPU was explicitly boosted to one core for 9.668 seconds to finish startup, then restored to 0.1 **before** the unchanged simulator resumed. The 20-second actor-provisioning request still timed out; zero actors/orders/assignments were persisted. That mixed startup must never be reported as a strict capped cold-start pass. [Cold evidence](../reports/postgres-cpu-resources.json), [phase record](../reports/postgres-cpu-phases.json), [warm evaluation](../reports/postgres-cpu-warm-evaluation.json).

Uncapped load samples observed approximately 0.55–1.10 average CPU cores after readiness, including initial business-request/JIT work; this is not a steady-state lower bound. Local strict capping also does not establish Render's exact scheduling/burst behavior. **The code migration passes functional/load checks, but the requested 300-order evaluation is not verified on Render Free CPU.** No security/correctness guarantee or workload was weakened to disguise that result.

## Deployment gates

The review-only Blueprint defines one Free Docker web service and one native Free PostgreSQL 17 database in Frankfurt, no worker/disk/Redis/paid resource, and auto-deploy off. Private `fromDatabase` host/port/database/user/password references construct the JDBC URL. External SQL access is denied; any separately approved external probe must use a narrow IP allowlist and `sslmode=verify-full`.

Upstash TomatoEval remains unchanged. Load tests used isolated local Redis; public smoke subsequently verified API/Swagger/SSE/webhook/evaluation/Groq behavior against existing Upstash. The full cloud workload remains unverified; see the actual Render results. Credentials stayed ignored/private; the mandated public evaluation webhook test secret is the only intentional shared test value.

Render Free PostgreSQL is 1 GB, one per workspace, expires after 30 days and has no managed backups. Free web services sleep after 15 minutes without inbound traffic, pausing asynchronous workers. Export before expiry; never enable paid upgrades automatically. Follow [the setup guide](RENDER_FREE_SETUP.md) only after explicit push/deployment approval.

Sources verified 2026-12-26: [Render Free](https://render.com/docs/free), [PostgreSQL locking](https://www.postgresql.org/docs/17/explicit-locking.html), [clocks](https://www.postgresql.org/docs/17/functions-datetime.html), [pgJDBC TLS](https://jdbc.postgresql.org/documentation/ssl/), [private network](https://render.com/docs/private-network), [Blueprint syntax](https://render.com/docs/blueprint-spec), [Spring Boot Docker extraction](https://docs.spring.io/spring-boot/3.5/reference/packaging/container-images/dockerfiles.html).
