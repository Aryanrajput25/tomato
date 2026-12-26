> Current target: PostgreSQL 17 (user-approved migration). Older measured reports remain historical; see deployment/POSTGRESQL_MIGRATION.md for current executed evidence.

# Tomato requirements summary

Implement a Java 17 / Spring Boot modular delivery backend with PostgreSQL, Redis, JWT, orders, signed payments, asynchronous capacity-safe dispatch, SSE/ETA, grounded tool-calling support and operational administration.

Preserve the evaluator actor, offer, order and webhook contracts. Use row locks, durable idempotency, transactional outbox events, unique assignments and database capacity constraints. Test with actual PostgreSQL/Redis and geographically scattered load scenarios. Provide Docker, CI, Railway configuration and measured evidence.

The supplied earlier Node.js project informed compatible contracts, state rules, Haversine distance and test scenarios. Its persistence and dispatch implementation were replaced. Confirm that the assignment permits this reuse and AI assistance; the brief-unlock timing cannot be independently established. Commit history is retained.

See README.md, WALKTHROUGH.md and EVALUATION_CHECKLIST.md for implementation and evidence. The original detailed development brief is preserved locally outside the public tree.
