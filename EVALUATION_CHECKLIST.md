# Submission checklist — Azure

[API](https://tomato-aryan.indiasouthcentral.cloudapp.azure.com) · [Swagger](https://tomato-aryan.indiasouthcentral.cloudapp.azure.com/docs) · [OpenAPI](https://tomato-aryan.indiasouthcentral.cloudapp.azure.com/v3/api-docs) · [Health](https://tomato-aryan.indiasouthcentral.cloudapp.azure.com/actuator/health) · [GitHub](https://github.com/Aryanrajput25/tomato)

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

The unchanged public 300-order/100-rider evaluation delivered **300/300**, created orders in **117.394 seconds** (120-second limit), and measured **566 / 1117 / 2170 ms** dispatch p50/p95/p99. There were **0 failed requests, 0 double assignments, 0 capacity violations and 0 counter mismatches**. It received **153 SSE events**, rejected the deliberately late acceptance with 409, and reassigned the expired offer. Direct SQL confirms all 300 payments, assignments and complete state histories.

35 actual PostgreSQL/Redis integration tests pass per profile. See [final audit](AUDIT_REPORT.md) for security, reliability, evidence links and limitations. Historical MySQL/Render measurements remain in their original reports; Azure is the current submission target.
