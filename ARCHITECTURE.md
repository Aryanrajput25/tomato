# Architecture

One Spring Boot deployable, with PostgreSQL as the source of truth and Redis for locations, queueing and fan-out.

```mermaid
flowchart LR
  Client --> API[REST and SSE]
  API --> DB[(PostgreSQL)]
  API --> GEO[(Redis GEO and heartbeat)]
  DB --> Outbox[Outbox publisher]
  Outbox --> Stream[Redis Stream]
  Stream --> Worker[Dispatch worker]
  Worker --> DB
  Outbox --> PubSub[Redis Pub/Sub]
  GEO --> PubSub
  PubSub --> API
```

## Dispatch

1. Marking an order READY writes a `DISPATCH` row to `outbox_events` in the same transaction.
2. The publisher moves it to a Redis Stream, and a worker consumes it outside the HTTP request.
3. The worker locks the order row, searches nearby riders (nearest first), locks a candidate rider, checks capacity and route compatibility, then reserves capacity and creates a 30-second offer.
4. A sweep every 500 ms expires old offers and retries READY orders that have no pending offer. The same rider is not offered the same order again for 60 seconds.

## How double assignment is prevented

- Order and rider rows are locked (`FOR NO KEY UPDATE`) inside one READ COMMITTED transaction.
- A unique generated column allows only one PENDING offer per order.
- `assignments.order_id` is the primary key.
- A CHECK constraint keeps `reserved + active <= capacity`, and the reserve update repeats that condition.

## Accepting after the timeout

Expiry is compared with the database clock after the locks are taken, so a late accept gets 409 even if the sweep has not run yet.

## Location writes

A ping reads PostgreSQL once (authentication and rider check) and writes only to Redis: a GEO set plus a heartbeat key that expires after 60 seconds. When an instance has SSE subscribers, it also queries the affected orders.

## Payments

The HMAC is checked over the raw body, with a 300-second tolerance, before parsing. The event and payment are stored in one transaction, so replays have no second effect. An order cannot be ACCEPTED until it is paid.

## AI support

Order facts come from a restricted tool call with an ownership check. The reply is rendered from those facts, and invalid or unavailable model output falls back to a labelled template.
