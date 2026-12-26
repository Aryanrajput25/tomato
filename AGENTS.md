# Engineering rules
Keep the supplied reference read-only. Preserve Java 17, Spring Boot, PostgreSQL, Redis and snake_case API contracts.
Lock order: order, rider, offer. Never lock another order while holding a rider lock. Retry conflicts in fresh transactions.
Keep evaluator access disabled by default. Never hardcode credentials or log passwords/tokens.
Run Spotless and actual PostgreSQL/Redis Testcontainers checks after behavioral changes. Record only executed evidence.
Ask before GitHub push or external deployment. Preserve honest provenance and commit history.
