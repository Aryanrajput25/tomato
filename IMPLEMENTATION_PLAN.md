# Current implementation plan

Use PostgreSQL 17 + existing Redis architecture with Java 17/Spring Boot. Preserve locks, capacity constraints, idempotency, payment verification, asynchronous outbox/Streams dispatch, SSE/ETA, auth, tools and evaluator contracts. The supplied reference stays read-only.

Backup: `codex/backup-mysql-before-postgres`. Current branch: `codex/postgresql-migration`.

Run default and Render-free integration suites, isolated200/300-order load, CPU-constrained profiling, and genuine AI checks. Record executed evidence in `deployment/POSTGRESQL_MIGRATION.md`. Do not push, deploy, create another Redis database or incur charges. Render native Free PostgreSQL expires after 30 days.
