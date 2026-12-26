# Evaluation evidence

Target: 100 mandatory + 30 bonus points. No guaranteed score is claimed. VERIFIED below means the cited local evidence passed, not independent production certification.

## Preflight

- Final writable project: `/Users/aryanrajput/Desktop/tomato`, initially an empty, clean Git repository, remote `https://github.com/Aryanrajput25/tomato.git`.
- Read-only reference: `/Users/aryanrajput/Documents/Codex/2026-12-26/overview-tomato-does-50-000-orders/outputs/tomato-backend`. Inspected once; never modified. Compatible contracts, state rules, Haversine and test scenarios translated; no simulator was present.
- Java 17.0.19 and Maven 3.9.14 verified before implementation. Generated Wrapper pins Maven 3.9.9.
- Docker 29.8.1 installed; daemon initially stopped. Started Docker Desktop, verified server 29.8.1, then used real MySQL 8.4 and Redis 7.4 containers.
- GitHub API confirms public visibility and creation `2026-12-26T10:14:54Z` (15:44:54 IST). Brief unlock time cannot be independently established. See `reports/repository.json`. No commits/push or Railway deployment were performed.

## Criterion audit

| Area | Points | Local status | Evidence |
|---|---:|---|---|
| M1 API, JWT roles, expiry, ownership, validation, errors, docs | 10 | VERIFIED | `exactContractsAuthenticationOwnershipAndEvaluationGate`, `expiredForgedAndWrongRoleJwtsAreRejected` (including missing expiration), `oversizedChunkedBodiesAreRejected`; Docker OpenAPI has all 10 required route paths |
| M2 state graph, unpaid acceptance/pickup guards, decimal money, cancellation, concurrent customer-scoped idempotency | 15 | VERIFIED | `simultaneousHttpIdempotencyAndFingerprintConflicts` (16 simultaneous HTTP creations), `paymentsRawSignatureReplayValidationAndPaidStateMachine`; MySQL unique/DECIMAL constraints |
| M3 GEOSEARCH, five-second pings, TTL/offline exclusion, restoration and cleanup, no per-ping SQL writes | 10 | VERIFIED | `nearestOfflineAndHeartbeatRestoration`, `surgeChangesRadiusAndExpiredHeartbeatIsCleaned`; simulator movement; `Locations.ping` Redis-only mutation |
| M4 outbox/Streams, row locking, unique active offers/assignments, capacity, late acceptance, races, recovery | 20 | VERIFIED locally | `concurrentDispatchAndDuplicateAcceptanceCapacityTwo`, `capacityOneCompetingOrdersAndDuplicatePaymentConcurrency`, `simultaneousAcceptanceExpiryCancellationRaces` (12 rounds, six simultaneous operations), `expiryLateAcceptanceNextRiderAndCapacityOne`, `databaseConstraintsRejectOverloadAndDuplicatePending`, `outboxStreamDuplicatesAbandonedRecoveryAndReconciliation`; both simulator invariant audits |
| M5 authenticated SSE snapshot/movement/status, stale state, ETA, Pub/Sub | 15 | VERIFIED locally | `sseInitialMovementStatusAndEta`; both simulator SSE counts; `TrackingRedis` shared channels and subscription cleanup; Docker lifecycle smoke |
| M6 raw-byte HMAC, timestamp/type/amount validation, transactionally unique events/effects | 10 | VERIFIED | `paymentsRawSignatureReplayValidationAndPaidStateMachine`, `webhookUsesOriginalUtf8BytesOverHttp`, simultaneous duplicate payment test; simulator signed payments |
| M7 actual tool protocol, scoped reads, factual validation, delay classes, fallback | 10 | VERIFIED with HTTP protocol stub; live provider UNVERIFIED | `realAiToolProtocolAndInvalidFactsRejected` executes two real HTTP exchanges and tool results; `supportGroundingClassificationOwnershipAndProviderFailure`, `allOperationalDelayClassesUseLiveEvidence`; no external AI credentials supplied |
| Engineering: Flyway/MySQL constraints, Java 17/Maven, real-service tests, Docker, config, health/metrics/logs, docs/CI/Railway config | 10 | VERIFIED locally; hosted deployment UNVERIFIED | `./mvnw spotless:apply verify` execution; production image build; all Compose services healthy; `reports/docker-smoke.json`; `.github/workflows/ci.yml`, `railway.toml`, README and WALKTHROUGH |
| Route-aware batching | +10 | VERIFIED locally | `batchingCompatibilitySurgeBoundsAndAtomicRateLimit` checks compatible and incompatible pickup routes; capacity-two/acceptance/release tests; ETA stop allowance |
| Surge-aware dispatch | +10 | VERIFIED locally | `surgeChangesRadiusAndExpiredHeartbeatIsCleaned` checks 5 → 10 km expansion, bound and feature disablement |
| Atomic Redis actor rate limits | +10 | VERIFIED locally | `batchingCompatibilitySurgeBoundsAndAtomicRateLimit` synchronizes 12 requests against limit 5 and checks 429/Retry-After; default limits pass both simulations |

## Executed results — 26 December 2026

The final regression suite has **19 tests, zero failures, zero errors, zero skips**, using MySQL 8.4 and Redis 7.4 Testcontainers. Final test duration: 14.89 seconds, with clean resource teardown. Generated source/test formatting passes Google Java Format through Spotless. Machine-readable test evidence is in `reports/tests.json`; local detailed reports are generated under `target/surefire-reports/`.

| Scenario | Created / assigned / delivered | Actual MySQL creation span | Failed requests | Capacity / duplicate / counter violations | Client dispatch p50 / p95 / p99 | SSE events |
|---|---|---:|---:|---|---|---:|
| 200 orders, 100 moving riders, paced over 30 s | 200 / 200 / 200 | 29.8369 s | 0 | 0 / 0 / 0 | 3174 / 4979 / 5251 ms | 97 |
| 300 orders, 100 moving riders, paced over 120 s | 300 / 300 / 300 | 119.5922 s | 0 | 0 / 0 / 0 | 556 / 870 / 924 ms | 171 |

Full durations including actor setup and delivery drain: 39.496 s and 124.824 s. Creation spans above were independently measured from persisted MySQL created_at values in the two isolated sequential cohorts. Both scenarios completed delivery and released capacity. Both simulator processes exited successfully. Reports: `reports/simulator-200.json`, `reports/simulator-300.json`.

Docker image build succeeded. Compose app, MySQL and Redis health checks passed. A separate HTTP smoke test exercised evaluator creation, signed payment, ACCEPTED/READY, real offer acceptance, movement, PICKED_UP/DELIVERED, GET order and grounded support. `/v3/api-docs` exposes all 10 exact contract paths. See `reports/docker-smoke.json`.

Initial verification exposed Redis decoder, batching and consumer-group startup defects. They were fixed and tests rerun before the successful results above. One earlier simulator attempt was stopped during diagnosis; its output is not represented as a passing run.

## Remaining verification and explicit limits

- No live paid AI provider call: requires AI_API_KEY and a compatible model. The actual HTTP tool protocol and factual rejection are tested against a local provider stub, and the missing-provider response explicitly says grounded_fallback.
- No Railway deployment, DNS/TLS verification or GitHub push; approval is required before either external publication action. CI is configured but has not executed remotely.
- Tests cover abandoned stream consumers and stranded READY/outbox recovery; they do not exhaustively inject host crashes at every instruction or a multi-node infrastructure partition. Pub/Sub implementation is cross-instance; SSE tests run one application instance.
- SSE reconnects with current state rather than durable missed-event replay. Travel ETA uses geometric routing with configurable bounds, not traffic data or a mapping provider. Delay classification is operational evidence, not a proven external root cause.
- Production identity enrollment, automatic refunds and operational data-retention policy are external/future integrations. No benchmark establishes 50,000 orders/day production capacity.
