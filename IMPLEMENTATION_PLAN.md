# Implementation progress

All implementation work is in tomato. The original tomato-backend folder remains read-only.

| Phase | Status | Evidence |
|---|---|---|
| 0 Preflight and reference inspection | Complete | Both paths, clean Git/remote, Java 17, Maven, Docker verified; public remote verified with GitHub API |
| 1 MySQL/Redis/auth/evaluator hooks | Complete | Flyway, Security, Evaluation; ownership/JWT/evaluator tests |
| 2 Orders/state/idempotency/payments | Complete | Concurrent HTTP idempotency, state guards, raw UTF-8 signatures, replay and duplicate payment tests |
| 3 Locations/offline handling | Complete | GEOSEARCH, Lua heartbeat/cleanup, restoration tests, five-second simulator pings |
| 4 Durable dispatch/concurrency/recovery | Complete | Outbox, Streams consumer group/XAUTOCLAIM, row locks, DB invariants, capacity/race/recovery tests |
| 5 SSE and ETA | Complete locally | Initial/status/movement SSE tests and both simulator runs |
| 6 AI support | Complete; external provider verification pending credentials | Actual tool protocol and evidence validation tested via local HTTP provider; explicit fallback |
| 7 Integration tests and simulator | Complete | 19 real-service tests pass; 200/100 and 300/100 complete with zero invariant violations |
| 8 Bonus features | Complete locally | Route-compatible batching, bounded surge radius, atomic actor rate limits; tests pass |
| 9 Audit/deployment configuration/docs | Complete locally | Docker build/startup/smoke, Wrapper, CI, Railway configuration, README/WALKTHROUGH/evidence ledger |

Reference reuse: snake_case contracts, Haversine formula, state/cancellation rules, signed webhook shape and test scenarios. SQLite locks, polling queue and simulated tool-call claims were replaced. No reference simulator existed; a new API-driven simulator was written.

Known external limits: no live AI key, no hosted deployment, no push, CI not run on GitHub. See EVALUATION_CHECKLIST.md for criterion-specific evidence and limitations. No score is guaranteed.
