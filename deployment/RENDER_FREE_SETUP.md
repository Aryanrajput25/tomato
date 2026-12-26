# Render + Filess + Upstash: step-by-step, no card

Status: local preparation in progress; external databases and public deployment are not verified. Do not enter payment details or select a paid plan. Keep the existing local stack/data intact. New provider tests use an empty, isolated evaluation database, never a migration of current data.

## 1. Filess first: verify the database can qualify

1. Open [Filess](https://filess.io/free-mysql-hosting/), register and verify your email. Choose **Free**, then create an empty database with engine **MySQL**, preferably **8.4**. Do not choose MariaDB, PostgreSQL or a paid upgrade.
2. Record its exact server version, region, hostname, port, assigned database name, username and password. The free database allows five connections and 10 MB including indexes. We use a three-connection application pool, leaving room for tools. Version/constraint/locking/TLS behavior still has to pass live checks. [Filess documents TLS on Free](https://docs.filess.io/docs/features/security-encryption/), but the actual certificate chain and hostname must still verify.
3. Open the existing private `.env.providers` in the repository root. It was created with mode 600 and is ignored by Git. Fill DATABASE_URL, DATABASE_USER and DATABASE_PASSWORD using `deployment/providers.env.example`. Use plain `KEY=value` lines, no shell commands. Do not paste credentials into chat or put the password in the URL.
4. The URL must retain `sslMode=VERIFY_IDENTITY`, UTC settings and the assigned database name. If Filess does not support verified TLS, stop and report that restriction. Do not switch to disabled TLS, `trustServerCertificate`, or `useSSL=false`. If a custom CA is necessary, save the certificate privately and report its file path; a MySQL-only truststore needs configuration before preflight. Do not replace the JVM trust roots used by Upstash/Groq.
5. Set `PROVIDER_PREFLIGHT_ISOLATED=true` only for this empty database. The checker refuses populated users and rolls back constraint test records. Flyway schema creation is intentional; no existing database is copied or deleted.

## 2. Upstash: a claimed Free database

The connected account now has **TomatoEval**, created explicitly on Free in eu-west-1 with eviction/auto-upgrade disabled. Use it; do not create a duplicate. Its real Lua/GEO/Streams command checks passed via MCP and scratch keys were removed. TCP/TLS and Pub/Sub delivery remain to be checked with the application client.

1. Open [Upstash Console](https://console.upstash.com/), create/sign into an account without payment details, and create one **Free Redis** database near the MySQL/Render region. Use a normal account-owned database, not an anonymous three-day database.
2. Do not choose Pay As You Go, Fixed, Prod Pack, backups/add-ons or automatic paid upgrades. Keep eviction disabled for queue correctness; stop if any required setting needs payment.
3. Copy its **standard Redis TCP/TLS** host, port, password and default username into `.env.providers`. Do not use its REST URL or REST token. Set `SPRING_DATA_REDIS_SSL_ENABLED=true`. The existing Lettuce/Spring client is retained.
4. Free limits currently include 250 MB, 500K commands/month and 10 GB bandwidth. Observe remaining quota before load tests. Idle polling and health checks are tuned, but finite command quota is still a deployment limitation. See [pricing](https://upstash.com/docs/redis/overall/billing).

Tell the assistant only when the private file is ready and the MySQL version; never send secret values. Connecting the Render/Upstash plugins permits deployment management without posting credentials in chat. If those connectors are skipped, dashboard setup remains possible.

## 3. Run provider compatibility checks before deploying

From the repository root:

```bash
python3 scripts/provider_preflight.py
```

This compiles a standalone probe, captures detailed logs privately under `.local/` and writes only sanitized results to `reports/provider-preflight.json`. It checks:

- Actual MySQL 8 version and TLS, unchanged V1/V2 Flyway migrate/validate.
- Enforced rider-capacity CHECK, foreign keys, pending-offer generated unique index, assignment uniqueness, and row locking with SKIP LOCKED.
- Upstash verified TLS, multi-key Lua, GEOSEARCH, MGET/TTL, Streams groups/read/claim/ack/delete and Pub/Sub using isolated scratch keys that are removed afterward.

The checker intentionally refuses missing credentials, a populated users table, an unverified TLS URL or a custom CA not yet configured. It never runs FLUSHDB. A pass is compatibility evidence, not a load-performance claim. The preflight's Flyway schema remains in the otherwise empty database for subsequent app tests. If any phase fails, investigate it without weakening constraints or verification.

Next run the application with the opt-in `render-free` profile, the actual provider endpoints and a **512-MB/no-swap and 0.1-CPU container limit**, matching the [documented Free compute plan](https://render.com/docs/compute-plans.md). Verify Flyway/Hibernate startup, then use `scripts/simulate.mjs` and the real AI/admin/SSE scripts. Do not declare external readiness from the local-only database benchmark. Compare connection timeouts, command quota, storage growth, memory/OOM and 300 created within 120 seconds, with all deliveries and zero invariant/request failures.

## 4. Render account and free service (after preflight)

1. Open [Render Dashboard](https://dashboard.render.com/), create an account using GitHub, and choose the $0/Hobby workspace. If signup requires a card for this account, stop: no payment details are authorized.
2. Authorize only the Tomato repository as needed. Do not modify MailQ or create a paid worker, disk, managed database or other service.
3. After the tested changes are pushed and CI succeeds, create a Blueprint from this repository's `render.yaml`, or use New Web Service with Docker and the same settings. **Creating/applying a Blueprint triggers deployment:** do this only after provider preflight and constrained load tests pass. The requested deployment is authorized only on Free.
4. Review: exactly one Docker **web** service, **Free**, one instance, no additional resources. Region is provisionally Frankfurt; select the closest available region to Filess/Upstash before creation. Auto-deploy is off. Use `/actuator/health/readiness` for frequent platform probes. Check `/actuator/health` separately for real database/Redis status.
5. Fill DATABASE_URL/USER/PASSWORD, REDIS_HOST/PASSWORD, ADMIN_EMAIL and AI_API_KEY through private Render variables or a secure connector. REDIS_PORT must match the Upstash panel. Reuse the existing Groq key from ignored `.env`; confirm its organization remains on Free. Do not change the provider to a mock or claim fallback is genuine AI.
6. Render generates stable random JWT_SECRET and ADMIN_PASSWORD. Store them privately. Bootstrap is true for the initial deployment; after verifying admin login, set ADMIN_BOOTSTRAP_ENABLED=false. Do not regenerate the JWT secret on each deploy.
7. Required settings are present in `render.yaml`: evaluator enabled, payment test secret, API limit6000, rider location120, offer30 seconds, offline60 seconds, actual Groq base URL/model and TLS Redis. The `render-free` profile bounds Tomcat threads and uses maximum3/minimum1 SQL connections. JAVA_TOOL_OPTIONS sets a 256-MB max heap plus native-memory/thread bounds inside the512-MB container. Normal tiered compilation is retained, as used in the passing memory benchmark.

[Blueprint reference](https://render.com/docs/blueprint-spec), [Render secret variables](https://render.com/docs/configure-environment-variables).

## 5. Verify the public hostname before submission

Use the returned `https://...onrender.com` hostname. Require successful health/readiness, `/docs`, `/v3/api-docs`, evaluator actors, signed/replayed raw payment webhooks, dispatch/acceptance and expired-offer409, customer ownership, admin delays, live SSE snapshot/movement/status/heartbeats/reconnect, actual Groq tool calls and all bonuses. Run 200/300 scenarios one at a time with isolated evaluation data, genuine five-second pings and separate result labels. No paid upgrade is authorized if performance fails.

Render Free still sleeps after 15 minutes without inbound traffic, stops its in-process workers while asleep and may cold-start for about a minute. It can suspend unusually high external database/API traffic. This configuration cannot remove those free-platform limitations. Explicitly disclose them to the evaluator and report public results independently of the local evidence.

## What changed in the application

Only the free profile, scheduled polling cadence and outbox wakeup changed. Transactions, lock order, capacity CHECKs, unique indexes, payment verification, API contracts, AI tools and matching algorithms remain intact. The normal profile retains its existing polling intervals. In the free profile, stream polling idles for up to30 seconds; publishing a dispatch event wakes this instance immediately and a nonempty batch keeps polling quickly. MySQL READY/expiry maintenance still runs every500ms. Other instances reconcile durable READY rows as before. Abandoned-stream scans run every30 seconds (up to roughly40 seconds from a crash with the existing10-second idle threshold); MySQL reconciliation provides independent progress. Location physical cleanup runs every30 seconds; exact heartbeat TTL/timestamp checks still enforce60-second offline detection.

Prepared Blueprint passed the current public JSON Schema. Aryan's workspace is confirmed and has no existing services. Public-schema validation passed. The standalone CLI requires its own login (the connected MCP session already works); platform plan validation remains pending and can use the connected Render workflow after the tested files are pushed. The standalone provider checker compiles but has not run against external credentials. The initial 512-MB-only 300-order run succeeded (379.27 MiB peak); it does not establish 0.1-CPU throughput. The first CPU-limited cold start hit the prior2-second Redis initialization timeout; free-profile connection/command timeouts are now10 seconds and are being retested.

Strict local0.1-CPU cold start with C1-only compilation completed in **597.398 seconds** (JVM process elapsed618.594 seconds), with no OOM. This is a strict local approximation, not a measured Render cold start. The warm300-order test is now in progress; no external readiness is claimed.

Final local CPU assessment: the strict0.1-CPU C1-only experiment reached readiness but **both unmodified simulator attempts timed out at evaluator actor creation**, with zero orders created. This is not a passing300-order test and no concurrency results are inferred from it. C1-only compilation was not retained in the public template because it did not establish acceptable performance. `reports/render-free-cpu-assessment.json` records the failure. External provider tests and actual Render performance remain unverified; no Render service has been created. `reports/upstash-command-preflight.json` records real server-side command passes, with TCP/TLS and Pub/Sub listener delivery still pending.
