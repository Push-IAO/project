# Backend Engineering Log — Issues, Fixes & Unique Decisions

This document records **every real issue we hit building and hardening the Tomato backend**, how each was diagnosed and fixed (with exact commit SHAs and measured numbers), and **every unique engineering decision** that differentiates this implementation from a typical CRUD food-delivery API.

For the full system diagram, data model, Redis registry, and planned SolidJS frontend architecture, see [ARCHITECTURE.md](./ARCHITECTURE.md).

---

## 1. Chronological Issues Faced & Fixes

| # | Commit | Area | Issue / Symptom | Root Cause | Fix Implemented |
| ---: | --- | --- | --- | --- | --- |
| 1 | `1348bf0` | Quarkus 4 / JPA 4 / Jakarta REST 4 | Deprecation warnings (`executeUpdate`, `bcryptHash`) & unhandled `IOException` on `SseEventSink.close()` | Quarkus 4.0.2.1 bundles Jakarta Persistence `4.0.0-M8` & Jakarta REST `4.0.0` (removed/deprecated older methods) | Replaced deprecated calls, handled `IOException` explicitly around SSE close |
| 2 | `1348bf0` | Concurrency | Deadlock under parallel `acceptOffer` calls | Competing riders could lock `dispatch_offers` / `riders` / `orders` in inconsistent orders | Enforced strict **`orders`-first lock ordering** inside `OfferService.acceptOffer` so all contenders serialize on one row |
| 3 | `1348bf0` | SSE / Browser Auth | Browser `EventSource` cannot send `Authorization: Bearer` headers | W3C `EventSource` API does not support custom HTTP headers | Added pre-auth Vert.x [SseQueryTokenFilter.java](./backend/src/main/java/com/tomato/filter/SseQueryTokenFilter.java) promoting `?token=<jwt>` on `*/track` paths before SmallRye JWT runs |
| 4 | `e8980d4` | Testing | Noisy expected stack trace in `FallbackExceptionMapper` unit test | Unit test intentionally threw `RuntimeException("secret stack")` while logger printed at `ERROR` | Adjusted test/logging behavior so unit test output stays clean and signal-rich |
| 5 | `075b58a` | Load Sim (`200` orders / `100` riders) | `36` errors (`500 DATABASE_ERROR`), webhook p50 `5.5s`, offers p50 `193ms`, only `47` delivered | Pool starvation: nested `REQUIRES_NEW` tx in payment webhook held 2 DB connections; dispatch held DB connection during Redis I/O; empty offer polls hit Postgres | Rewrote [PaymentWebhookService.java](./backend/src/main/java/com/tomato/service/PaymentWebhookService.java) as single-tx (`dontRollbackOn = ApiException.class`); split connection-free Redis phase in dispatch; added `rider:pending_offers` Redis `SCARD` fast path; fixed TTL stamp; mapped acquisition timeout → `503 DB_BUSY` |
| 6 | `075b58a` | Graceful Shutdown | `IllegalStateException: EntityManagerFactory is closed` & `Failed to XACK` on shutdown | Background dispatch thread still ran after Hibernate tore down during shutdown | Switched [DispatchWorkerService.java](./backend/src/main/java/com/tomato/service/DispatchWorkerService.java) to bounded virtual threads (`Semaphore`) with `ShutdownEvent` stop flag and orderly drain |
| 7 | `e999408` | Native Docker Build | `.dockerignore` blocked `COPY mvnw pom.xml .mvn src`; GraalVM image lacked `unzip` & had JDK `25.0.2` vs Quarkus `25.0.4` | Overly strict `.dockerignore` and mismatched builder image | Fixed `backend/.dockerignore`; switched [Dockerfile](./backend/Dockerfile) to `ubi10-quarkus-mandrel-builder-image:jdk-25` with conditional `unzip` install and `LC_ALL=C` |
| 8 | `e999408` | Native Runtime | `SecureRandom` in image heap & missing JSON reflection classes (`ApiErrorResponse`, webhook/support DTOs) | Static eager `SecureRandom` init in `UuidV7` and missing `@RegisterForReflection` on records serialized by Jackson | Made `UuidV7` `SecureRandom` lazy + `--initialize-at-run-time=com.tomato.utils.UuidV7`; added `@RegisterForReflection` on `ApiErrorResponse`, `OrderTrackingEvent`, `PaymentWebhookData`/`Event`, and `SupportDtos.*ToolResult` |
| 9 | `fc173d6` | JPA 4 / Hibernate Startup | `Query.getResultList()` deprecated warning + `HHH100046` startup DB metadata stack trace + raw `500` on transient Postgres connection drops | Hibernate tried connecting eagerly on boot; transient socket drops (`08001`/`08003`/`08006`) fell through as `500` | Switched `DispatchOfferRepository` to `createNativeQuery(..., Object[].class)`; added `start-offline: true`, `version-check.enabled: false`, `db-version: 16.0`, lazy pool (`min-size: 0`, `initial-size: 0`); added shared `mapTransientDbError(...)` in [PersistenceExceptionMapper.java](./backend/src/main/java/com/tomato/advice/PersistenceExceptionMapper.java) returning `503 DB_UNAVAILABLE` + `Retry-After: 1` |
| 10 | `7f74909` | Redis Hosting / Cost | Idle Redis loops measured `~8.8M` cmd/mo (`102` cmds / `30s`) vs Upstash Free's `500k` cmd/mo limit | Blocking `XREADGROUP` + `5s` offline/deadline sweepers fire continuously even with zero traffic | Switched to **Render Key Value Free (`Valkey 8.1.13`, unlimited commands)**; lowered `REDIS_MAX_POOL_SIZE` `24 → 12` (ceiling `50`); removed local Redis Docker/volumes; added `keepalive-worker/` (`*/10` min `/q/health/live` only) |
| 11 | `025f616` | GitHub Actions CI | `exit code 126` on `./mvnw test` + Node 20 action deprecation warnings | `backend/mvnw` committed as mode `100644` (non-executable) and actions on v4/v3 | Set `backend/mvnw` mode `100755` + `chmod +x mvnw`; upgraded `actions/checkout@v5`, `actions/setup-java@v5`, `docker/setup-buildx-action@v4` |
| 12 | `9b34156` | Native CI Build Time | Native image CI job taking `~30 min` | `-O3` LLVM optimization + `4g` Xmx causing `58%–65%` GC overhead + no `.m2` BuildKit cache + `mode=max` cache uploads | Switched `-O3 → -O2` (`NATIVE_OPT_LEVEL`), raised CI `NATIVE_BUILD_XMX=8g`, added `--mount=type=cache,target=/root/.m2` in Dockerfile, switched GHA cache to `mode=min`, added `timeout-minutes: 25` |
| 13 | `9b34156`, `194f871` | Code Maintainability | Duplicated parsing, active-order encoding, access checks, ETA dispatch, and 3 unused repo methods | Rapid feature iteration across services | Extracted `ParseUtils`, `ActiveOrderCoords`, `OrderAccessPolicy`, `EtaCalculator.forOrder(...)`, `SupportDtos.*.error(...)`; computed `riderToActivePickupKm` once in `RouteBatchingScorer`; removed 3 dead repo methods |
| 14 | `1fb25ea` | CI Native Verification | Native smoke-check container exited with `exit code 7` (connection refused) | Running with `DB_ACTIVE=false` deactivated datasource bean injection required by startup/repositories | Switched CI smoke test to `DB_ACTIVE=true` with unreachable dummy JDBC URL (`nonexistent-host.invalid`), verified Redis `PONG` inside `/q/health/ready`, and printed container logs on failure |
| 15 | `194f871` | AI Reliability | Unbounded concurrent Gemini calls, slow hangs, and repeated calls during `429`/quota exhaustion | Direct LangChain4j call with `15s` timeout and no circuit breaker | Added zero-dependency [AiCallGuard.java](./backend/src/main/java/com/tomato/service/AiCallGuard.java) (blank-key fast skip, `Semaphore(4)`, breaker threshold `3`, immediate open on `429`/quota, `60s` cooldown, 1 half-open probe), lowered timeout to `10s`, unified deterministic fallback |
| 16 | `348dbe0` | OpenAPI 3.1 Docs | `@OpenAPIDefinition` (`contact`, `license`, `description`, tag descriptions) & `@SecurityScheme(bearerAuth)` silently missing from `/q/openapi`; duplicate generic `SecurityScheme` emitted | SmallRye OpenAPI ignores `@OpenAPIDefinition` on plain POJOs; `application.yml` overrode `info-title`/`info-version` and auto-added security | Made [OpenApiConfig.java](./backend/src/main/java/com/tomato/config/OpenApiConfig.java) `extends jakarta.ws.rs.core.Application`, removed conflicting `info-*` overrides, set `quarkus.smallrye-openapi.auto-add-security: false` |
| 17 | `7448afe` | Pre-Deploy Audit Fixes | Pending offers didn't count toward rider capacity; no unique index for 1 `PENDING` offer/order; manual `ACCEPTED` required after payment; concurrent duplicate `POST /orders` returned `409 IDEMPOTENCY_IN_PROGRESS`; `120/min` default rate limit throttled rapid offer polls; unbounded streams on `25 MB` `noeviction` Valkey; doc mismatches (`IDEMPOTENCY_KEY_REUSED`, `5s` expiry sweeper) | High-concurrency & `25 MB` free-tier edge cases | Updated `RESERVE_RIDER_OFFER` Lua (`active + SCARD(pending) < cap` + atomic `SADD`), added `V3__unique_pending_offer_per_order.sql` (`uq_dispatch_offer_pending_order`), auto-accepted `PLACED → ACCEPTED` on `payment.succeeded` with idempotent manual `ACCEPTED` (Option A), added non-tx `2s` wait-and-replay loop on `createOrder`, exempted `GET .../offers` + `accept`/`decline` and raised `default=300`/`location=60`, added `XADD MAXLEN ~` (`10000`/`2000`), and aligned docs to code (`IDEMPOTENCY_CONFLICT`, `1s` expiry sweeper) |
| 18 | `5550f87` | `V3` Conflict Rollback Poisoning | When `V3` blocked a duplicate `PENDING` offer insert, `DispatchAttemptService` left the rider in `dispatch:tried:{orderId}` and kept looping over nearby riders | Loop continued after `inserted == false`, poisoning every eligible candidate without sending any offer | Added `srem(dispatch:tried:{orderId}, best.rawRiderId())` and immediate `return;` on insert conflict because another worker already holds the live offer |
| 19 | `070ac53` | Redis Pool Exhaustion (`wait queue 256`) | `POST /api/eval/actors` logged `141 × io.vertx.core.http.ConnectionPoolTooBusyException: Connection pool reached max wait queue size of 256` on Render | `Uni.join().all(ops)` in `EvalActorService`, `RiderLocationService`, and `DispatchAttemptService` checks out **1 Vert.x pool connection per command** instead of pipelining onto 1 connection (`200` riders = `400` concurrent checkouts vs `max-pool-size: 12` + `max-pool-waiting: 256`); `EvalActorService` also held a Neon `@Transactional` JDBC connection during Redis seeding | Added `SEED_RIDER_META_BATCH` and `BATCH_HGETALL` Lua scripts + chunked (`100` keys/call) helpers in `RedisLuaExecutor` (`1` connection, `1` RTT per chunk), moved `EvalActorService` Postgres batching into `QuarkusTransaction.requiringNew()`, removed unused `ReactiveRedisDataSource` injections from all 3 services, added `RedisBatchHelpersUnitTest` |
| 20 | `ebb978c` | Dispatch Reliability & JWT Hardening | DLQ'd orders stayed `READY` forever; `MAX_CANDIDATES_PER_RADIUS=20` hid rider #21+; expired riders stayed in `dispatch:tried` for `2h`; unacked stream messages never re-dispatched; `expireDueOffers` deleted Redis deadlines before DB commit; `application.yml` shipped a public default `JWT_SECRET` | Missing DB reconciler, hardcoded caps/TTLs, Redis-before-DB expiry order, and default prod secret | Added DB-backed `@Scheduled(every = "15s")` reconciler (`expireStalePendingOffersReturningRefs` with `FOR UPDATE SKIP LOCKED` + `findStuckReadyOrderIds`, clearing `dispatch:tried` and re-enqueueing), raised `maxCandidatesPerRadius` to `200`, lowered `triedTtlSeconds` to `300s`, committed DB expiration before Redis cleanup, removed prod `JWT_SECRET` default (profile-scoped `%dev`/`%test` only), and rejected blank/`< 32B`/placeholder secrets in `JwtSecurityConfig` |
| 21 | `782b836` | `NOGROUP` Auto-Recovery | If Valkey restarts/flushes (`Persistence Mode: Off`) or was unreachable at boot, `XREADGROUP` fails with `NOGROUP` forever until backend restart | `ensureConsumerGroup()` ran only once before `consumeLoop()`'s `while` loop | Added `handlePollError` + cause-chain `isNoGroupError` check in `DispatchWorkerService` to call `ensureConsumerGroup()` (`XGROUP CREATE ... 0 MKSTREAM`) automatically on `NOGROUP`, plus unit test in `DispatchReliabilityUnitTest` |
| 22 | `this commit` | Idle Reconciler Churn & Starvation | After `700/100` ended with `52` orphaned `READY` orders and `0` online riders, the `15s` reconciler kept logging `re-queued=50 stuck READY order(s)` forever; also queried Neon every `15s` when idle and always fetched the oldest `50` rows | `reconcileOnce()` didn't gate on online riders/deadlines, lacked a per-order cooldown or max-age cutoff, and had no cursor past `LIMIT 50` | Added Redis `ZCOUNT riders:heartbeat` / `ZCARD dispatch:offer_deadlines` idle gate (`idleDbSweepClean` skips DB completely after boot sweep when idle so Neon can sleep), skipped `READY` re-queueing when `0` riders are online, added `ready_at` rolling cursor, `dispatch:reconcile_cooldown:{orderId}` (`SET NX EX 60`), and `reconcileMaxAgeSeconds` (`1800s`), plus 2 unit tests in `DispatchReliabilityUnitTest` |

---

## 2. Verified Benchmark & Verification Progression

See [METRICS.md](./METRICS.md) for the complete latency percentile tables, resource footprint, and reproduction commands.

| Stage | Environment | Key Metrics |
| --- | --- | --- |
| **Pre-optimization load sim** (`200` orders / `100` riders) | Local JVM + Neon + Redis | Delivered: `47`, Errors: `36` (`500 DATABASE_ERROR`), Webhook p50: `5.5s`, Offers p50: `193ms` |
| **Post-`075b58a` load sim** (`200` orders / `100` riders) | Local JVM + Neon + Redis | Delivered: **`109`**, Errors: **`9`** (`4×` drop), Webhook p50: **`1.0s`** (`5.5×` faster), Offers p50: **`9.3ms`** (`20×` faster) |
| **Native Docker smoke & load** (`e999408`) | `512 MB` Docker (`ubi10-micro`, `227 MB` image) | Boot: **`1.5s`**, Idle RAM: **`20.95 MiB`**, Post-load RAM: **`72.82 MiB`**, Delivered: **`50 / 50`**, Errors: **`0`**, SIGTERM shutdown: **`2.6s`** |
| **Live Render Key Value suite** (`Valkey 8.1.13`, TLS) | Remote Neon test branch + Singapore Key Value | **`17 / 17` live integration tests passed** (`2m 55s`), Post-test RAM: **`1.50M / 25.00M`**, Clients: **`1 / 50`**, zero overflows |
| **Current unit test suite** (`348dbe0`) | JDK 25 / Surefire | **`50 / 50` unit tests passed**, live `/q/openapi` (`39,588` bytes) & `/docs/` HTTP `200` |
| **Pre-deploy 300/100 load sim** (post-V3 & Lua fixes) | Local JVM → Neon `test` + Singapore Valkey `8.1.13` (TLS, rate limits ON) | **`300/300`** created/paid/accepted/ready, **`1,500`** pings, **`1,400`** offer polls, **`235`** delivered, **`0` errors**, **`0` double-booking**, **`0` over-capacity**, Webhook p50: **`837.5ms`** *(cross-region RTT from laptop to Singapore adds ~200–300ms vs `<1ms` on Render)* |

---

## 3. What Makes This Backend Unique

Every non-standard engineering decision below was chosen intentionally for speed, correctness under races, native-image efficiency, and zero-cost survivability:

### 1. Application-Assigned Monotonic `UUIDv7` + JDBC Batching
- Most CRUD backends use PostgreSQL `SERIAL`/`IDENTITY` (which **disables** Hibernate JDBC insert batching) or random `UUIDv4` (which causes B-tree index fragmentation).
- [UuidV7.java](./backend/src/main/java/com/tomato/utils/UuidV7.java) generates time-ordered RFC 9562 keys with a lazy runtime `SecureRandom` (native-image safe), paired with `statement-batch-size: 50`, `reWriteBatchedInserts=true`, and `prepareThreshold=0` for PgBouncer compatibility.

### 2. Eight Atomic 1-RTT Server-Side Lua Scripts
- Instead of multi-round-trip `GET` → check → `SET` logic, `Uni.join().all(...)` pool floods, or heavy distributed locks (Redlock), [RedisScripts.java](./backend/src/main/java/com/tomato/config/RedisScripts.java) puts every hot mutation and batch read inside a single atomic Valkey Lua execution (`PING_LOCATION`, `RESERVE_RIDER_OFFER`, `COMMIT_OFFER_ACCEPT`, `RELEASE_RIDER_SLOT`, `EVICT_OFFLINE_RIDER`, `RATE_LIMIT_CHECK`, `SEED_RIDER_META_BATCH`, `BATCH_HGETALL`) — eliminating TOCTOU races, connection pool overflows, and network latency simultaneously.

### 3. Single-Transaction Payment Webhook Audit (`dontRollbackOn`)
- Standard JPA webhook handlers either lose audit rows when throwing `400`/`404`/`409` or open nested `REQUIRES_NEW` transactions that **deadlock small connection pools under webhook bursts**.
- [PaymentWebhookService.java](./backend/src/main/java/com/tomato/service/PaymentWebhookService.java) uses `@Transactional(dontRollbackOn = ApiException.class)`: on invalid/mismatched events it writes **zero order mutations**, commits the single `payment_events` audit row, and still returns the proper HTTP error JSON — cutting webhook p50 latency from `5.5s → 1.0s`.

### 4. Five-Layer Double-Booking & Over-Capacity Defense
- Combines **Redis Lua reservation** + **strict `orders`-first lock ordering** + **atomic conditional SQL `UPDATE`** + **PostgreSQL partial unique indexes** (`uq_dispatch_offer_accepted_order`, `uq_dispatch_offer_pending_pair`) + **post-commit Redis sync**. Even if Redis is flushed mid-flight or two workers race on the exact same millisecond, PostgreSQL physically refuses to assign two riders to one order or exceed rider capacity.

### 5. Zero-DB Hot Paths
- **Rider GPS pings (`5s` frequency)**: Normal pings take **1 Redis RTT and 0 Postgres queries** because active order pickup/dropoff coordinates are cached in `rider:active_coords:{riderId}`.
- **Offer polling (`GET /api/riders/{id}/offers`)**: Checks `SCARD rider:pending_offers:{riderId}` first — returning `{"offers": []}` without touching Postgres when empty (cut p50 from `193ms → 9.3ms`).
- **Location persistence**: Dirty IDs are drained every `30s` via chunked 1-RTT Lua `BATCH_HGETALL` (`100` keys/call, 1 connection) and flushed in **one PostgreSQL `unnest()` batch statement**.

### 6. Bounded Virtual-Thread Dispatch Worker & `@RunOnVirtualThread` HTTP Routes
- On Java 25, [DispatchWorkerService.java](./backend/src/main/java/com/tomato/service/DispatchWorkerService.java) pairs a single stream poller with `Executors.newVirtualThreadPerTaskExecutor()` capped by a `Semaphore` (`DISPATCH_WORKER_CONCURRENCY=4`) so I/O-heavy Redis/DB calls never pin OS threads while free-tier pools stay protected — plus clean `ShutdownEvent` draining.
- Nine blocking HTTP endpoints (`OrderController` ×3, `RiderController` ×4, `PaymentWebhookController` ×1, `SupportController` ×1) are annotated with `@RunOnVirtualThread`, keeping the Vert.x event loop unblocked under concurrent Neon/Valkey/Gemini calls.

### 7. Compact, Tool-Grounded AI Prompt + Zero-Dependency Circuit Breaker
- Rather than stuffing huge system prompts or pulling in heavy resilience libraries that bloat native images:
  - [OrderSupportAiService.java](./backend/src/main/java/com/tomato/service/OrderSupportAiService.java) uses a **3-line `@SystemMessage`** so small fast models (`gemini-3.1-flash-lite`) stay focused on calling real `@Tool` methods.
  - [AiCallGuard.java](./backend/src/main/java/com/tomato/service/AiCallGuard.java) implements a lock-free concurrency cap + circuit breaker + half-open probe + `429` fast-open in `160` lines of pure Java, falling back to deterministic order facts without ever breaking the response contract.

### 8. Native Image & Free-Tier Discipline (`0.1 vCPU`, `512 MB`, `50` Valkey Conns)
- Offline Hibernate startup (`start-offline: true`, `min-size: 0`, `initial-size: 0`) so cold boots never block on sleeping Neon computes.
- Tuned Mandrel 25 native binary (`227 MB`, `1.5s` boot, `~21 MiB` idle, `~73 MiB` post-load).
- Sized `REDIS_MAX_POOL_SIZE=12` so zero-downtime Render rolling deploys peak at `28 / 50` connections.
- `keepalive-worker/` pings `/q/health/live` **only**, keeping Render awake without burning Neon compute or idle Redis pools.

### 9. O(1) Bonus Algorithms in Pure Java
- **Route Batching** ([RouteBatchingScorer.java](./backend/src/main/java/com/tomato/utils/RouteBatchingScorer.java)): Evaluates `P1→P2→D1→D2` vs `P1→P2→D2→D1` in constant time using Haversine + bearing cosine.
- **Surge Assignment** ([SurgeCalculator.java](./backend/src/main/java/com/tomato/utils/SurgeCalculator.java)): Quantizes demand into `0.025°` geo-cells and discounts compatible batched riders under surge (`>= 1.25x`) to lift fleet throughput.

### 10. Strict Single-Contract Errors & OpenAPI Accuracy
- Every failure across REST, Bean Validation, Jackson, JWT, optimistic locking, transient DB errors (`503` + `Retry-After: 1`), and unhandled exceptions returns the same `ApiErrorResponse` with `request_id` correlation.
- `OpenApiConfig extends Application` + `auto-add-security: false` guarantees the live `/q/openapi` spec and `/docs/` UI match actual controller behavior exactly.

---

## 4. Evaluator Walkthrough Cheat Sheet

| Question | Short Technical Answer |
| --- | --- |
| **How do you prevent double assignment?** | Five layers: Lua `RESERVE_RIDER_OFFER` pre-check → strict `orders`-first row lock → conditional `UPDATE orders SET rider_id=... WHERE rider_id IS NULL AND status='READY'` → conditional `UPDATE riders SET active_orders=active_orders+1 WHERE active_orders < capacity` → PostgreSQL partial unique index `uq_dispatch_offer_accepted_order`. |
| **What happens when a rider accepts after the 30s timeout?** | The `1s` deadline sweeper marks the offer `EXPIRED` and re-enqueues the order. A late `POST .../accept` fails `findPendingOfferMetaForRider(..., now)` (checks `status='PENDING' AND expires_at > now`) and returns `409 OFFER_UNAVAILABLE` without modifying the order or rider slot. |
| **How do location writes scale?** | Each `5s` ping is **1 atomic Lua RTT** into Valkey GEO/HASH/ZSET and **0 Postgres queries** (active order coords cached in Redis). Postgres is updated only every `30s` via chunked 1-RTT Lua `BATCH_HGETALL` and a single batched `unnest()` write. |
| **How do you prevent double spending / duplicate webhooks?** | HMAC-SHA256 verification over raw bytes with a `300s` replay window, followed by a single-transaction insert into `payment_events` protected by `UNIQUE(event_id)` — duplicates return `200 { status: "DUPLICATE" }` with zero double state transitions. |
