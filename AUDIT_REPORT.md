# Azure final verification — 27 December 2026

[API](https://tomato-aryan.indiasouthcentral.cloudapp.azure.com) · [Swagger](https://tomato-aryan.indiasouthcentral.cloudapp.azure.com/docs) · [OpenAPI](https://tomato-aryan.indiasouthcentral.cloudapp.azure.com/v3/api-docs) · [Health](https://tomato-aryan.indiasouthcentral.cloudapp.azure.com/actuator/health) · [GitHub](https://github.com/Aryanrajput25/tomato)

The unchanged public 300-order/100-rider evaluation delivered **300/300**, created orders in **117.394 seconds** (120-second limit), and measured **566 / 1117 / 2170 ms** dispatch p50/p95/p99. There were **0 failed requests, 0 double assignments, 0 capacity violations and 0 counter mismatches**. It received **153 SSE events**, rejected the deliberately late acceptance with 409, and reassigned the expired offer. Direct SQL confirms all 300 payments, assignments and complete state histories.

| Requirement | Result | Executed evidence |
|---|---|---|
| M1 authentication, roles, validation and errors | PASS | Public register/login, wrong password, forged/old JWT rejection, ownership/admin denials; full integration suite |
| M2 order state, money and idempotency | PASS | 20 concurrent identical creates produce one order; conflicting request 409; SQL histories for 300 complete lifecycles |
| M3 GEO, online status and location ingestion | PASS | 100 riders moving every five seconds; real Redis GEO/TTL; SQL-path and stale-location regressions |
| M4 asynchronous dispatch and concurrency | PASS | Original load, direct SQL invariant audit, capacity constraints, unique assignments, transactional outbox, expiry/reassignment and late 409 |
| M5 SSE tracking and ETA | PASS | Public Caddy-proxied authenticated SSE, live rider location/ETA and delivered event; original load SSE events |
| M6 signed payments and replay protection | PASS | 300 real signed payments; unsigned/forged/stale/tampered signatures rejected; ten concurrent webhook replays have one effect |
| M7 grounded tool-calling AI | PASS | Six genuine Groq responses; actual order/status/location/ETA and PAYMENT_PENDING tools; cross-customer 403 |
| Route-aware batching bonus | PASS | Two compatible capacity-two orders assigned to the same rider and delivered; positive ETA; incompatible-route integration tests |
| Surge bonus | PASS | Rider 6.116 km away gets two offers beyond the base 5 km radius; bounded radius regressions |
| Redis rate-limit bonus | PASS | Actual configured 120/min location bucket: 120 successes, five HTTP 429 responses with Retry-After |
| Engineering and deployment | PASS | Java 17, PostgreSQL 17/Redis 7.4, Flyway, Docker health, 35 tests per profile, green source CI, HTTPS Swagger Try it out |


All 34 existing tests (including the original 31) are preserved; one HTTPS forwarding regression brings the total to **35 passing tests in each of the default and render-free profiles**, with zero failures/errors/skips. [Source CI](https://github.com/Aryanrajput25/tomato/actions/runs/52073423065) passed both profiles.

## Security and operations

JWT and PostgreSQL credentials were rotated without data loss; old JWT/password rejection and new-password acceptance were checked. The evaluator webhook secret was preserved. `.env` is mode 600, ignored and untracked. No secret values are included in evidence. PostgreSQL/Redis have no host bindings and app 8080 binds only to loopback. Caddy replaces untrusted forwarding headers; both spoof tests and browser HTTPS Try it out returned the canonical HTTPS server. Public sensitive-file/metrics requests are denied.

All containers use `unless-stopped`; a real app process crash restarted automatically and recovered healthy. Both named volumes survived container recreation with nonempty SQL data and a Redis AOF sentinel. Docker and Caddy are enabled at boot. Caddy certificate storage persists on the VM and automatic HTTPS is active; the current certificate expires 27 March 2027. Future renewal is configured, not claimed as a time-tested future event. The service needs neither an SSH tunnel nor the MacBook; shutdown of the MacBook and VM reboot were not physically performed. This is one VM without cross-host failover or off-VM backup; a private pre-rotation dump exists on the VM. No additional cloud resources or paid upgrades were created.

## Evidence and measurement limits

- [Original unchanged load](reports/azure-public-300.json), [direct Azure SQL audit](reports/azure-database-audit.json), [resource samples](reports/azure-load-resources.json).
- [Contracts](reports/azure-contracts.json), [auth](reports/azure-auth.json), [public SSE smoke](reports/azure-smoke.json), [genuine AI](reports/azure-live-ai.json), [bonuses](reports/azure-bonus.json).
- [Rotation](reports/azure-security-rotation.json), [TLS/port isolation](reports/azure-https-security.json), [restart/persistence](reports/azure-reliability.json), [integration tests](reports/azure-integration.json).

The original simulator file is unchanged. Its `database_audit` is null because it ran locally against HTTPS, not against a local Compose database. The separate SQL report audits the actual Azure database using the exact new order-ID set before/after the run, with no concurrent order writers. Sampled invariants supplement physical CHECK/unique constraints; sampling alone is not proof of every instant. Dispatch measurements include client polling and network delay, rather than isolated worker execution. Intentional security-test 401/403/409/422/429 responses are separate from the load's zero failed requests. The deliberate pre-load crash accounts for the application's restart count of one; no load restart/OOM occurred.

ETA is geometric rather than a road-routing guarantee; SSE reconnect starts from a fresh snapshot. Refunds, trusted rider/restaurant enrollment and published-event retention remain production extensions. This run verifies the specified workload, not 50,000 orders/day or high availability. PostgreSQL is the user-approved replacement for the original MySQL requirement. Original reference/AI assistance provenance is retained. Historical Render failure results remain unchanged in their reports and are not current Azure failures.

![Browser HTTPS Try it out proof](reports/azure-swagger-https.png)

---

## Historical MySQL audit (superseded deployment)

> Historical MySQL audit, before the PostgreSQL migration. Current findings and limitations: [PostgreSQL migration](deployment/POSTGRESQL_MIGRATION.md).

# Final correction audit

The existing modular Spring Boot implementation was retained. Corrections are targeted; MySQL remains authoritative for assignments, reservations and state.

| Review issue | Resolution / evidence |
|---|---|
| Patch applicability | Initially unapplied; `git apply --check` passed and patch applied. Original preserved locally and ignored; no reference files changed. |
| Retry flooding | Due READY rows retry directly in the background scheduler using durable next_dispatch_at; pending offers are excluded. Initial READY/outbox/Streams and explicit expiry events remain intact. Corrected 300-order run has 301 events, including one intentional expiry. |
| Surge N+1 / location lookups | One aggregated capacity IN query plus one demand query; regression confirms two queries with 100 riders. GEOSEARCH heartbeat values use multiGet and timestamp validation. |
| CI / formatting | Spotless apply/check and full verify pass: 27 tests, no failures/errors/skips. CI runs the same check/verify command with read-only repository permissions and a timeout. Existing base-commit remote run is green; corrected source commit remote CI is green: [run 51952358994](https://github.com/Aryanrajput25/tomato/actions/runs/51952358994). |
| HTTP status errors | JSON-only body routes reject unsupported Content-Type with consistent 415. Malformed JSON is 400, validation 422, auth 401, ownership 403 and illegal transitions 409. Empty-body offer acceptance remains compatible. |
| Real AI / latest location | Groq `openai/gpt-oss-120b` selected from live available models. Three support questions completed six genuine upstream responses with actual authorized tool data and checked factual fields. Answer/JSON includes latest rider coordinates, status, ETA and supported delay reason. Cross-customer request is 403; fallback and hallucination rejection remain tested. |
| Registration/login | BCrypt cost 12; case-insensitive unique email; password validation including 72-byte bound; JWT expiration/compatibility; duplicate 409, incorrect credentials 401, public privilege escalation 403. Public accounts are CUSTOMER only. |
| Admin bootstrap | Explicit environment flag and secret credentials; transactional/idempotent creation, no password overwrite and no ordinary-account upgrade. Tested locally and in final Docker service. |
| Operational delays | `/api/ops/delays` ADMIN only; shared real classifier, timestamps, bounded keyset pages; verified admin 200 / ordinary 403 / unauthenticated 401 and PAYMENT_PENDING accuracy. |
| OpenAPI | Typed actor/offer/order/auth/payment/support/error/delay schemas, examples/status codes, correct public/JWT security and SSE documentation. Raw webhook signature verification is preserved. |
| Rate limit | Evaluation environment sets RATE_LIMIT_API=6000; location and auth attempts have separate atomic Redis buckets. Genuine exhaustion returns 429/Retry-After; both load runs have zero failed requests. |
| Location SQL path | Own-rider ingestion: one fresh users/riders join, zero SQL writes; no stale authorization cache. With SSE subscribers, additional current assignment/snapshot/ETA queries remain. Admin cross-rider writes add an existence check. JDBC-spy and immediate role-change rejection tests pass. |
| Repository hygiene / provenance | Secrets, .env variants, build output, patch and local originals are ignored. Public prompt/progress/evidence notes are sanitized. Original Node contract/algorithm/test-scenario reuse is disclosed; confirm assignment rules permit reuse and AI assistance. Commit history was not rewritten. |
| Railway | Connected account inspected read-only. Existing project is unrelated. A new Tomato project with backend, MySQL 8.4, Redis and two volumes is concretely planned; push/deployment approved, but Railway rejected project creation because the trial expired. Paid-plan/spending-cap approval is required. No resources were created; public URL, proxy SSE and deployed verification remain pending. |
| Regression / walkthrough | Full actual-service suite plus independent original/corrected geographically scattered scenarios; README, WALKTHROUGH and evidence ledger updated to match actual mechanisms. |

## Actual measurements

| Scenario | Delivered | Creation span | p50 / p95 / p99 | Queue events | Failed requests | Duplicate / capacity / counter violations | Successful late accepts |
|---|---:|---:|---|---:|---:|---|---:|
| Original commit: 300 orders, 100 riders | 300 | 117.845 s | 933 / 3451 / 4494 ms | 515 | 0 | 0 / 0 / 0 | 0 |
| Corrected: 300 orders, 100 riders | 300 | 118.004 s | 551 / 884 / 1007 ms | 301 | 0 | 0 / 0 / 0 | 0 |
| Corrected: 200 orders, 100 riders | 200 | 29.204 s | 531 / 919 / 986 ms | 201 | 0 | 0 / 0 / 0 | 0 |

Ten restaurant sites span approximately 5 km; customers are scattered; five creation flows run concurrently; riders move every five seconds; payments are genuinely signed and deliveries complete. Each run withholds one offer and verifies a rejected late request, expiry and reassignment. Corrected queue counts are initial orders plus that deliberate retry. The reviewer's 79-second/3,733-event measurements were not reproduced. Overlapping attempts were discarded; final runs are independently isolated. Results do not establish production capacity or a guaranteed score.

Machine evidence: `reports/tests.json`, `reports/dispatch-comparison.json`, the three `*-scattered-*.json` reports, `reports/live-ai.json`, `reports/docker-smoke.json`, `reports/docker-ops.json`, `reports/ci.json`.

## Files changed

- Core corrections: `Dispatch.java`, `Locations.java`, `WebConfig.java`, `ApiException.java`, `Api.java`, `Support.java`, `Tracking.java`, `Security.java`; patch formatting in `Orders.java`.
- Added `Accounts.java`, `Ops.java`, `ApiSchemas.java`, `V2__account_credentials.sql`; extended `BackendTest.java`.
- Simulator/live checks: `scripts/simulate.mjs`, `scripts/verify-live-ai.mjs`, `scripts/verify-ops.mjs`.
- Configuration: `compose.yaml`, `.env.example`, `.gitignore`, `.dockerignore`, `.github/workflows/ci.yml`.
- Documentation/evidence: README, WALKTHROUGH, MASTER_PROMPT summary, AGENTS, IMPLEMENTATION_PLAN, EVALUATION_CHECKLIST, this report, deployment plan and JSON reports.

## Remaining approval and limits

Corrections are published and source-commit remote CI passed. Railway project creation was rejected because the trial expired; obtain paid-plan/spending-cap approval, then deploy and verify public TLS URL, health/docs, evaluator actors, signed payments, dispatch/acceptance, proxy SSE, real provider, admin delays and all three bonuses. Exact variables and remaining steps: `deployment/RAILWAY.md`. Remote CI is verified for the corrected source commit; public deployment is not.

No technical AI credential blocker remains: the provided key is stored only in ignored private environment/local configuration and never included in reports. Generic ETA, snapshot-style SSE reconnect, refunds, trusted restaurant/rider enrollment and retention limits are documented in the evidence ledger. The target remains all 130 criteria points without guaranteed marks.
