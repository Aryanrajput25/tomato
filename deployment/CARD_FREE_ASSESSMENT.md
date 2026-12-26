# Card-free hosting assessment — 26 December 2026

Decision: **do not deploy the 300-order evaluation yet**. No investigated combination is verified to satisfy the current no-card, zero-charge, unchanged-architecture requirements. No accounts, databases or tunnels were created. No application code, schema, local data or running configuration was changed by this assessment.

## Render + external services

| Component | Verified published facts | Assessment for Tomato |
|---|---|---|
| Render Free Docker web service | 512 MB RAM; 750 shared free instance-hours/month; sleeps after 15 minutes without inbound traffic; roughly one-minute cold start; ephemeral filesystem; SSE supported. Free/no-payment-method operation is documented, but account-specific verification must be checked. | Existing Dockerfile/PORT is compatible. Scheduled workers run inside the web process while it is awake; they stop during sleep. No separate paid worker is needed or authorized. Memory and external database latency require a real load test. |
| Filess Free MySQL | No card; two databases, 10 MB each including indexes; five simultaneous connections per database; remote access; weekly backups; shared resources/no SLA. Version availability is selected in its panel. | Best identified genuine MySQL candidate, **not compatibility-verified**. Require MySQL 8.4 preferred (8.0.16+ is the minimum for enforced CHECK syntax, not a full compatibility guarantee), InnoDB, TLS and successful exact Flyway migrations. Current 24-connection pool exceeds its limit. |
| Upstash Free Redis | No card; 250 MB, 500K commands/month, 10 GB bandwidth, published 10K commands/sec. Standard Redis TCP/TLS access and durable storage are available. | Better candidate than a low-throughput Redis free tier. Must verify this app's actual GEO, Lua, Streams consumer groups/recovery, Pub/Sub and TTL behavior over TLS. Monthly command budget is a significant background-polling limit. Do not replace Lettuce with its REST SDK. |
| Redis Cloud Free | 30 MB, 30 connections, 5 GB monthly bandwidth, 100 ops/sec in the published free plan. | Its 100-ops/sec limit is below the simulator's nominal offer-polling rate even before other operations; not recommended for this evaluation. No-card enrollment was not independently confirmed. |
| Render Free Key Value | New instances run Valkey 8, rather than Redis 7.4; free instances lose all data on restart. Private same-region access is available. | Protocol-compatible candidate only if the assignment permits Valkey. It does not preserve the existing Redis engine/persistence setup. Do not silently substitute it. Memory/connection quotas must be confirmed in the creation form. |
| Aiven MySQL | Free MySQL tier retired; current Developer MySQL costs $5/month. | Excluded. Its free PostgreSQL offer would require an unapproved engine migration. |
| TiDB / MariaDB / PostgreSQL | MySQL-wire compatibility is not identical engine/locking/constraint behavior. | Excluded under the instruction to retain the existing database architecture and concurrency guarantees. No categorical claim that current TiDB lacks foreign keys is made. |

Sources: [Render free service rules](https://render.com/docs/free), [Render compute pricing](https://render.com/pricing), [Render SSE support](https://render.com/hosting/apis), [Filess limits](https://filess.io/free-mysql-hosting/), [MySQL CHECK enforcement](https://dev.mysql.com/doc/refman/8.0/en/create-table-check-constraints.html), [Upstash limits](https://upstash.com/docs/redis/overall/billing), [Upstash Redis protocol](https://upstash.com/docs/redis/features/restapi), [Redis Cloud limits](https://redis.io/docs/latest/operate/rc/subscriptions/view-essentials-subscription/essentials-plan-details/), [Render Key Value engine/persistence](https://render.com/docs/key-value), [Aiven retirement](https://aiven.io/free-mysql-database-retired).

Render also reserves the ability to suspend free services with unusually high service-initiated Internet traffic, including external databases/APIs. It publishes no safe threshold for this workload. Background jobs and outgoing SSE heartbeats are not a guarantee against inbound-idle shutdown. A paid background worker, paid persistent disk, or synthetic keepalive scheme is not part of this proposal.

## Evidence from this existing project

Read-only inspection of the retained local MySQL 8.4.11 load-test databases found:

- `tomato_load_300`: 12 tables, **1.984 MiB** table/index allocation.
- `tomato_load_200`: 12 tables, **1.391 MiB**.
- Current local app container memory snapshot: **685.7 MiB**; Redis 10.14 MiB; MySQL 348.8 MiB. These are current snapshots, not resource maxima or a Render benchmark. The JVM currently has a larger memory allowance; a lower heap may work, but has not been tested.

Thus Filess storage is not an immediate demonstrated failure for one run, but repeated evaluations and indexes can exhaust 10 MB. Five SQL connections plus cross-provider latency are more immediate risks. A 24-connection Hikari pool is not suitable for that account. One 512-MB Render instance is not proven sufficient by the existing larger-memory local result.

The project requires enforced capacity CHECKs, foreign keys, a stored generated pending-offer column with a unique index, assignment uniqueness, READ COMMITTED transactions, `FOR UPDATE` and `FOR UPDATE SKIP LOCKED`. Testing only `SELECT 1` or accepting a MySQL-compatible connection string cannot establish these guarantees.

Redis must support GEOADD/GEOSEARCH, heartbeat expiry, Lua EVAL with the actual multiple keys, MGET, PUBLISH/SUBSCRIBE, XADD/XGROUP/XREADGROUP/XACK/XDEL/XAUTOCLAIM, including the response shapes expected by the existing Lettuce code. The stream consumer polls every 100 ms with no blocking timeout; recovery also runs every two seconds. At approximately ten idle reads per second, 500K commands would last about 13.9 hours from those reads alone. Network latency lowers polling frequency and sleep pauses it; other commands consume allowance too. This is an estimate from source, not a measured Upstash bill or quota test. Disable auto-upgrade and use only the explicitly Free database plan.

## Conditional preflight, before any Render deployment

Only proceed after the actual free accounts/endpoints exist without a card, and the user permits isolated provider testing. Never copy or migrate current local data. Use an empty evaluation database with fresh test actors.

1. In the Filess panel, select **MySQL**, record exact version/region, and confirm free limits and a verified TLS connection. Read-only checks include `SELECT VERSION(), @@version_comment, @@transaction_isolation;`, `SHOW SESSION STATUS LIKE 'Ssl_cipher';`, `SHOW GRANTS;` and `SHOW ENGINES;`. They must identify the actual server and secure session. Schema privileges and matching version are necessary, not sufficient.
2. Apply the existing V1/V2 Flyway migrations unchanged only to that isolated database; retain Hibernate validation. Test invalid capacity inserts, duplicate pending offers, duplicate assignments, foreign keys and simultaneous accept/expiry/cancellation races. Do not remove failing constraints or convert to another engine.
3. Use standard Spring environment overrides, rather than source changes, for a conservative trial: `SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE=3`, `SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE=1`, and `JAVA_TOOL_OPTIONS=-Xmx256m -Xss512k`. These are untested trial settings, not proven production sizing. Retain transactional boundaries and locks.
4. For public MySQL, use Connector/J `sslMode=VERIFY_IDENTITY` with the provider CA trusted. Preserve `connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true`. Do not disable certificate verification to make a free endpoint connect.
5. For Upstash, use existing `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD` plus Spring's `SPRING_DATA_REDIS_SSL_ENABLED=true` (and `SPRING_DATA_REDIS_USERNAME=default` if required). Do not set a REST URL in REDIS_HOST. Verify actual command compatibility, Pub/Sub delivery and stream recovery with a unique scratch prefix; do not flush a shared database.
6. Benchmark the unchanged application locally with a **512-MB container limit** and these remote endpoints before considering Render deployment. Measure process memory, SQL pool timeouts, storage growth and Redis command consumption. The existing 27-test Testcontainers run is a regression baseline, not evidence against these provider endpoints.
7. Only if those tests pass, approve the free Render web service using the existing Dockerfile; no card or paid worker/disk. If signup requests payment details, stop. Preserve JWT/admin/Groq secrets in service variables, not source or reports. Keep EVAL_MODE_ENABLED=true, PAYMENT_WEBHOOK_SECRET=whsec_aiopen_r2_test, RATE_LIMIT_API=6000, OFFER_TIMEOUT_SECONDS=30, RIDER_OFFLINE_SECONDS=60, and existing Groq base URL/model. Confirm Groq itself remains on its Free tier.
8. Finally, test the real Render public hostname: health, Swagger schemas, evaluator actors, raw signed webhook/replay, dispatch/acceptance/late 409, live SSE snapshot/location/status/heartbeats/reconnect, admin delays, real AI tool responses and all bonuses. Run both isolated 200/300 scattered scenarios; require 300 created in <=120 seconds, all delivered, zero failed requests, duplicate assignments or capacity violations. Keep providers comfortably under quota with capacity for the evaluator's subsequent runs.

If any stage fails, report it; do not deploy an unverified combination or claim local results establish cloud suitability. No external provider endpoint or 512-MB benchmark has passed these gates yet.

## ngrok fallback assessment

An ngrok **HTTPS** endpoint can expose the existing `localhost:8080` without changing MySQL/Redis or application code. Its free HTTP offering does not require the card verification imposed on raw TCP endpoints. It provides a stable assigned development domain and has no HTTP-response timeout, making live SSE technically feasible; external end-to-end streaming remains untested.

However, current free documentation lists **4,000 requests/minute**, **20,000 requests/month** and **1 GB/month** outbound transfer. Its pricing page additionally describes a **$5 one-time included usage credit**. Check both the actual account's rate limits and remaining credit before relying on it; do not assume an unlimited, permanently renewable tunnel.

The unmodified simulator polls 100 riders every 600 ms: approximately **10,000 offer requests/minute** when batches finish inside that interval. Five-second location pings add **1,200/minute**, plus order/payment/lifecycle requests. Nominal polling alone is about 20,000 requests in two minutes. WAN latency can reduce the rate, but it is not a safe way to avoid gateway 429s. Therefore ngrok Free is a demo/smoke-test fallback, **not suitable evidence for the unmodified 300-order evaluation**. A slower evaluator/client might fit, but that requires explicit assignment acceptance and a fresh quota calculation; no client change was made.

[ngrok free limits](https://ngrok.com/docs/pricing-limits/free-plan-limits), [pricing/HTTP versus TCP card verification](https://ngrok.com/pricing), [HTTP streaming limits](https://ngrok.com/docs/gateway/endpoints/http).

For a permitted, small supervised demo only:

```bash
brew install ngrok
ngrok config edit
# Add the free account's authtoken privately in the editor; never paste it into chat.
# Confirm local Docker health first:
curl -fsS http://localhost:8080/actuator/health
ngrok http 8080 --inspect=false
```

Copy the assigned HTTPS URL and externally check `/actuator/health`, `/docs`, signed webhook, SSE with an authorized customer and `scripts/verify-live-ai.mjs`. Browser HTML traffic may show a warning; a human can click through, while suitable clients can send `ngrok-skip-browser-warning: 1`. Non-browser curl/webhook clients normally bypass it. Do not make automated evaluators depend on interactive browser approval. Keep the Mac awake, Docker running and network connected. Expose only port 8080, never the MySQL or Redis ports. Keep local app/Groq credentials unchanged and private. Retain the application's 6000/minute API setting; ngrok's lower gateway cap remains separate.

## Practical recommendation

For now, retain the verified local Docker deployment and green GitHub CI. No fully verified, reliable, card-free public deployment meeting every evaluation requirement has been established. The Render + Filess + Upstash combination is a conditional prototype candidate that needs provider credentials and the preflight above. ngrok Free is useful for a smaller demonstration only; it should not be presented as ready for the current load evaluator. OCI Always Free is excluded by the newer no-payment-card requirement.
