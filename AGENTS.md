# Engineering rules
Implement only in this repository. The Documents/.../tomato-backend reference is read-only.
Java 17, Spring Boot 3, MySQL 8.4, Redis. Preserve snake_case API contracts.
Lock order: order, rider, offer; never acquire another order while holding a rider lock.
Use fresh transactions for retries. MySQL constraints are the last line of defense.
Never claim verification without execution evidence. No push or deployment without approval.
