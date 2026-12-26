# Implementation walkthrough

## Assignment and capacity

`Dispatch.dispatch` acquires the order with SELECT FOR UPDATE before inspecting offers. It checks READY, no finalized rider, and no pending offer. It searches Redis GEOSEARCH in nearest-first order, verifies a fresh heartbeat and actual Haversine radius, then locks the candidate rider. Under that lock it checks both counters, route compatibility and capacity. The conditional counter update and insertion of the pending offer share one MySQL transaction.

The generated `offers.pending_order` is order_id only while PENDING, otherwise NULL. Its unique index prevents multiple pending offers per order across all application instances. `assignments.order_id` is a primary key, preventing double final assignment. The rider CHECK enforces reserved >= 0, active >= 0 and reserved + active <= capacity. Redis never authorizes capacity.

`Orders.accept` first finds the offer's immutable order ID, then locks order → rider → offer. It rechecks the offer and order under these locks, converts reserved into active, inserts the unique assignment, updates the order and inserts a tracking outbox event. A previously accepted offer for the same rider returns the existing state without another counter update. `Dispatch.expire` and `Orders.release` follow the same order → rider → offer sequence. Cancellation and delivery release counters only when a guarded state update changes one row. Assignment rows retain `released=true` for audit.

MySQL deadlocks and transient lock failures are retried by `Db.transaction` in new REQUIRES_NEW transactions (four total attempts). A consumer failure leaves the stream entry unacknowledged; recovery or READY reconciliation retries it later. No worker sleeps while waiting for unavailable capacity.

Evidence: `concurrentDispatchAndDuplicateAcceptanceCapacityTwo`, `capacityOneCompetingOrdersAndDuplicatePaymentConcurrency`, `simultaneousAcceptanceExpiryCancellationRaces`, `databaseConstraintsRejectOverloadAndDuplicatePending`, plus the simulator database audits. Tests use synchronization barriers and inspect persisted counters and reservations, rather than merely successful responses.

## Acceptance after expiry

`Orders.accept` executes the predicate `expires_at > CURRENT_TIMESTAMP(6)` inside the locked transaction. Equality is expired. A late request returns OFFER_EXPIRED even if the expiry worker has not run. `Dispatch.expire` changes only a still-PENDING, expired offer, then releases reserved capacity once and creates a new dispatch outbox event. The expired rider is excluded for a 60-second per-order cooldown so the next eligible rider can be considered.

Evidence: `expiryLateAcceptanceNextRiderAndCapacityOne`, `simultaneousAcceptanceExpiryCancellationRaces`.

## Order creation and transitions

`Orders.create` locks the customer's persistent user row to serialize concurrent creations for that customer. The composite customer/key primary key and unique order_id are database backstops. A SHA-256 fingerprint covers canonical restaurant, decimal amount, units and destination. Same key/payload returns the existing order; a changed payload throws IDEMPOTENCY_CONFLICT. Key comparison is case sensitive.

`Orders.transition` locks the order, checks role and ownership, enforces the explicit state graph, paid acceptance and assigned pickup. Admin actors still pass business guards. READY state, status history and DISPATCH outbox insertion commit atomically. HTTP never calls dispatch. Cancellation is limited to pre-pickup states.

Evidence: `simultaneousHttpIdempotencyAndFingerprintConflicts`, `paymentsRawSignatureReplayValidationAndPaidStateMachine`, `exactContractsAuthenticationOwnershipAndEvaluationGate`.

## Outbox and worker recovery

`Dispatch.publish` locks an unpublished row with SKIP LOCKED, publishes to Redis Streams or the tracking Pub/Sub channel, then marks it published in the database transaction. A crash after publishing but before commit may duplicate the message; domain operations are idempotent. Different instances may publish different rows concurrently.

`Dispatch.consume` uses a Redis consumer group and Spring's typed Streams API. It acknowledges and deletes a stream record only after `dispatch` returns from its committed transaction. `Dispatch.recover` uses XAUTOCLAIM to transfer entries idle for at least ten seconds, carrying the returned cursor forward. `Dispatch.maintenance` expires offers and reconciles stranded READY orders, prioritizing older orders and persisting the next retry time. Published Redis data lost in a Redis restart is recoverable from READY state and offers; unpublished outbox rows are durable in MySQL. Redis group creation is synchronized locally and accepts BUSYGROUP across instances.

Evidence: `outboxStreamDuplicatesAbandonedRecoveryAndReconciliation`, duplicate dispatch tests, Docker/local restart verification. The recovery test creates an abandoned consumer message, ages it and processes it through XAUTOCLAIM.

## Location write scaling and tracking

`Locations.ping` writes Redis GEO coordinates, an expiring location/last-seen value, and a sorted heartbeat index in a Lua operation. Movement is published through Redis. It does not update MySQL. `Locations.get` verifies freshness in addition to TTL. `cleanup` atomically removes stale GEO/heartbeat entries, so a simultaneous newer ping cannot be removed by an old cleanup result. A new ping restores search eligibility. Polar coordinates remain valid API inputs; only the GEO index latitude is clamped to Redis's supported range and actual Haversine distance is rechecked.

`TrackingRedis` subscribes each application instance to shared status/assignment and movement channels. `Tracking.subscribe` authenticates ownership and sends an initial snapshot. `Tracking.send` rechecks authorization/expiration, handles send errors, and removes disconnected subscribers. A 15-second heartbeat refreshes status and stale/offline state. Reconnection obtains current state; timestamp event IDs do not promise durable event replay.

`Tracking.snapshot` calculates adjusted Haversine travel ETA with configured speed and road factor. Before pickup it includes rider → restaurant → customer; after pickup, rider → customer. Other batched stops add bounded distance and service allowance. Missing/stale location gives null ETA and explicit location state.

Evidence: `nearestOfflineAndHeartbeatRestoration`, `surgeChangesRadiusAndExpiredHeartbeatIsCleaned`, `sseInitialMovementStatusAndEta`, simulator movement and SSE event counts.

## Payments

`BodyLimit` preserves the original request bytes while capping all API POST bodies at 64 KiB, including chunked requests. `Api.payment` passes byte[] to `Payments.webhook`; HMAC is computed from timestamp-prefix bytes followed by the original body bytes. Timestamp tolerance is ±300 seconds and comparison uses MessageDigest.isEqual. JSON is parsed only after signature verification.

The order row serializes payment effects. `webhook_events.id` uniquely identifies a provider event; its fingerprint includes type, order and canonical decimal amount. Identical delivery retries have no second effect, conflicting ID reuse is rejected, amount must match, and cancelled orders reject new payment effects. `payments.order_id` is unique even if a provider supplies multiple successful event IDs.

Evidence: `paymentsRawSignatureReplayValidationAndPaidStateMachine`, `webhookUsesOriginalUtf8BytesOverHttp`, `capacityOneCompetingOrdersAndDuplicatePaymentConcurrency`.

## AI grounding

`Support.context` always checks order ownership through `Tracking.snapshot`. The read-only context contains live MySQL order/timeline/offer evidence and Redis location/ETA facts. `Support.classify` derives operational delay classes from paid state, status, offer history, heartbeat freshness and configurable age thresholds. For unassigned READY orders, `Dispatch.hasEligibleRider` checks actual fresh locations, capacity, route compatibility and offer cooldown. Available capacity with no offer is UNKNOWN; unavailable capacity is classified only after that read-only check.

`Support.ask` restricts the tool schema to the requested order, validates the actual model tool name and arguments, rechecks ownership inside the tool, sends tool results to the provider, then checks returned status/ETA/delay fields against that exact evidence. The answer text is rendered from verified facts. An unavailable provider, missing key or inconsistent answer is clearly marked `grounded_fallback`; tool_calls contains only calls actually executed. It never claims to know an unobserved cause.

Evidence: `realAiToolProtocolAndInvalidFactsRejected` uses a real local HTTP provider stub to exercise both requests and returns false status facts to test rejection. `supportGroundingClassificationOwnershipAndProviderFailure` and `allOperationalDelayClassesUseLiveEvidence` test ownership, fallback and operational classifications. A paid external AI provider has not been invoked without credentials.

## Bonus features

`Dispatch.compatible` limits batches to two orders, checks pickup proximity, route length, detour and remaining rider capacity while the rider is locked. `Tracking.snapshot` accounts for another delivery stop. `Dispatch.radius` computes nearby READY demand against fresh nearby available capacity, with configurable bounded expansion. `WebConfig` atomically counts per-actor API/location buckets in Redis; excess calls return 429 and Retry-After.

Evidence: `batchingCompatibilitySurgeBoundsAndAtomicRateLimit` tests compatible/incompatible pickups and simultaneous rate-limit consumption; `surgeChangesRadiusAndExpiredHeartbeatIsCleaned` demonstrates radius expansion and feature disablement. Capacity tests cover batch acceptance and release.

## Evidence and limits

See EVALUATION_CHECKLIST.md and reports/*.json for actual executed results. Tests use real MySQL 8.4 and Redis 7.4, including simultaneous requests and database invariants. Production load at 50,000 daily orders, live external AI and Railway deployment remain separate verification steps. The original Node reference was read only; API conventions, state rules, Haversine logic and test scenarios were translated, while its SQLite queue and persistence were replaced.
