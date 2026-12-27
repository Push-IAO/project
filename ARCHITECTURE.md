# Tomato Dispatch — System Architecture

> Real-time food delivery dispatch platform designed for **50,000 orders/day in one city**, zero double-booking under concurrent dispatch, sub-second rider location ingestion, live SSE tracking with dynamic ETA, signed payment webhooks, tool-grounded AI support, and zero-cost free-tier hosting.

For the chronological log of backend bugs fixed and unique engineering trade-offs, see [BACKEND_DECISIONS.md](./BACKEND_DECISIONS.md). For verified live test and `200/100` / `300/100` benchmark results, see [METRICS.md](./METRICS.md).

---

## 1. System Overview & Deployment Topology

The system is intentionally split into a **static SolidJS + Tailwind CSS frontend** (live on GitHub Pages via GitHub Actions at https://push-iao.github.io/project/) and a **single deployable Quarkus 4 native backend** running on Render Free (`0.1 vCPU`, `512 MB` RAM), backed by managed serverless PostgreSQL (Neon), managed Valkey 8.1 (Render Key Value Free), Google Gemini via LangChain4j, and a Cloudflare Worker cron keep-alive.

```mermaid
flowchart LR
    U["Browser / Mobile Web Clients"] --> FE["SolidJS SPA (GitHub Pages via Actions)"]
    E["Automated Evaluator / Load Sim"] --> API
    FE -->|"REST + Bearer JWT / SSE (?token=)"| API["Quarkus 4 Native API (Render Free, 512 MB)"]
    PSP["Payment Provider"] -->|"POST /api/payments/webhook (HMAC X-Signature)"| API
    W["Cloudflare Worker Cron (*/10 min)"] -->|"GET /q/health/live"| API
    API --> PG["Neon PostgreSQL (Pooled PgBouncer)"]
    API --> KV["Render Key Value / Valkey 8.1 (25 MB, 50 conns, noeviction)"]
    API --> AI["Google Gemini (gemini-3.1-flash-lite via AiCallGuard)"]
```

### Infrastructure Footprint (Free Tier)

| Component | Platform & Runtime | Limits / Sizing | Why Chosen |
| --- | --- | --- | --- |
| **Backend API & Worker** | Render Web Service, UBI 10 Micro (`227 MB` Mandrel 25 native image) | `0.1 vCPU`, `512 MB` RAM (`-R:MaxHeapSize=256m`, `maxDirectMemory=64m`) | `~1.5s` boot, `~21 MiB` idle, `~73 MiB` post-load — fits comfortably inside `512 MB` |
| **Primary Database** | Neon PostgreSQL (pooled PgBouncer for runtime; unpooled for Flyway) | Free tier; `DB_POOL_MAX=25`, `DB_POOL_MIN=0`, `DB_POOL_INITIAL=0` | Lazy pool + `start-offline: true` prevents boot failures and keeps idle compute sleeping |
| **Hot State / Queue / Geo** | Render Key Value Free (`Valkey 8.1.13`, Singapore) | `25 MB` RAM, `50` max connections, `maxmemory_policy: noeviction`, `REDIS_MAX_POOL_SIZE=12` | Unlimited commands (idle background loops alone burn `~8.8M` cmd/mo, exceeding Upstash Free's `500k`/mo cap) |
| **AI Support** | Google Gemini (`gemini-3.1-flash-lite`) via Quarkus LangChain4j | `GEMINI_TIMEOUT=10s`, `AI_MAX_CONCURRENT=4`, circuit breaker `3` fails / `60s` cooldown | Low-latency tool calling; guarded by `AiCallGuard` with deterministic fallback |
| **Keep-Alive Cron** | Cloudflare Workers (`keepalive-worker/`) | `*/10 * * * *` cron, `10s` fetch timeout, no retries | Prevents Render Free `15 min` inactivity spin-down; pings `/q/health/live` **only** so Neon stays asleep |
| **Frontend (Planned)** | GitHub Pages via GitHub Actions (`frontend/`) | Static CDN assets, zero server runtime | Zero cost, HTTPS out of the box, isolated deploys on `frontend/**` changes |

---

## 2. Frontend Architecture (SolidJS + Tailwind CSS on GitHub Pages)

The responsive SolidJS + Tailwind CSS v4 + Vite console lives in [frontend/](./frontend/) and deploys via [deploy-frontend.yml](./.github/workflows/deploy-frontend.yml) to **https://push-iao.github.io/project/**:
- **`solid-js`** `^2.0.5` & **`@solidjs/web`** `^2.0.5`
- **`tailwindcss`** + **`@tailwindcss/vite`** (v4 theme tokens + bundled `Instrument Sans` / `OFL.txt`)
- **`@solidjs/vite-plugin`** `^3.0.1`
- **`vite`** `^8.4.5` & **`typescript`** `~7.1.2`

### GitHub Actions Deployment Pipeline

[deploy-frontend.yml](./.github/workflows/deploy-frontend.yml) deploys `frontend/dist/` to GitHub Pages whenever `frontend/**` changes on `main`:

```mermaid
flowchart LR
    P["Push to main (frontend/**)"] --> CO["actions/checkout"]
    CO --> ND["actions/setup-node (Node LTS)"]
    ND --> B["npm ci && npm run build (VITE_API_BASE_URL)"]
    B --> UP["actions/upload-pages-artifact (frontend/dist)"]
    UP --> DP["actions/deploy-pages"]
    DP --> GH["https://<user>.github.io/<repo>/"]
```

### Static Hosting & Browser Integration Design

- **Subpath routing**: Configure Vite `base: '/<repo>/'` (matching the GitHub Pages project URL). Use hash routing (`#/orders/:id`) or copy `index.html` → `404.html` during build so deep links survive refreshes.
- **Zero secrets in bundle**: Only public build-time config (`VITE_API_BASE_URL=https://tomato-backend-latest.onrender.com`) enters `frontend/dist/`. No Gemini keys, webhook secrets, or JWT signing secrets ever live in the frontend.
- **CORS**: Set `CORS_ORIGINS=https://<user>.github.io` on the Render Web Service (comma-separated with `http://localhost:5173` for local dev).
- **Authentication & SSE**:
  - Standard REST calls attach `Authorization: Bearer <jwt>`.
  - Browser `EventSource` cannot send custom headers, so live order tracking connects to:
    `GET ${VITE_API_BASE_URL}/api/orders/{id}/track?token=<jwt>`
  - The backend's pre-auth Vert.x [SseQueryTokenFilter.java](./backend/src/main/java/com/tomato/filter/SseQueryTokenFilter.java) promotes `?token=` to `Authorization: Bearer <jwt>` before SmallRye JWT verification runs.
- **Cold-start UX**: Because Render Free wakes gently and Neon scales to zero, the frontend handles `503 DB_BUSY` / `503 DB_UNAVAILABLE` responses by honoring `Retry-After: 1` with clear inline status rather than failing silently.

### Planned Role-Based Views

| View / Role | Primary Backend Endpoints Used | Capabilities |
| --- | --- | --- |
| **Customer** | `POST /api/orders`, `GET /api/orders/{id}`, `GET /api/orders/{id}/track`, `POST /api/support/ask` | Place idempotent orders, watch rider position & live ETA via SSE, cancel when legal, ask tool-grounded AI support |
| **Restaurant** | `POST /api/orders/{id}/status` | Accept paid orders (`ACCEPTED`), mark prepared (`READY`) to trigger async dispatch, or cancel |
| **Rider** | `POST /api/riders/{id}/location`, `GET /api/riders/{id}/offers`, `POST /api/riders/{id}/offers/{offerId}/accept`, `POST /api/riders/{id}/offers/{offerId}/decline` | Stream GPS pings every `5s`, inspect active offers (with batching & surge metadata), accept/decline atomically, mark `PICKED_UP` / `DELIVERED` |
| **Admin / Ops** | `GET /api/ops/surge`, `GET /api/support/delays` | Live geo-cell surge heatmap and deterministic order delay classifications |
| **Eval Console** (optional) | `POST /api/eval/actors` | Provision test riders/restaurants/customers near coordinates when `EVAL_MODE_ENABLED=true` |

```mermaid
sequenceDiagram
    participant B as SolidJS SPA (GitHub Pages)
    participant A as Quarkus API (Render)
    participant R as Valkey (Pub/Sub + GEO)
    participant P as Neon PostgreSQL

    B->>A: POST /api/auth/login (email, password)
    A->>P: Verify BCrypt actor credentials
    A-->>B: 200 OK (HS256 JWT + role)
    B->>A: GET /api/orders/{id}/track?token=<jwt> (EventSource)
    A->>R: Subscribe track:order:{id}
    A-->>B: SSE event: snapshot (status, rider, ETA)
    Note over R,A: Rider sends 5s GPS ping -> Lua PING_LOCATION -> Pub/Sub
    R-->>A: OrderTrackingEvent (location, dynamic ETA)
    A-->>B: SSE event: location (live map + ETA update)
```

---

## 3. Backend Modular Architecture

The backend ([backend/src/main/java/com/tomato/](./backend/src/main/java/com/tomato/)) follows a strict, conventional layered package layout on **Quarkus 4.0.2.1** (Java 25, compile-time ArC CDI, Hibernate ORM / Panache, Jakarta REST 4, Jackson 3, SmallRye JWT, Flyway):

```mermaid
flowchart TB
    F["filter/ (Correlation, SecurityHeaders, SseQueryToken, RateLimit, CurrentActor)"] --> C["controllers/ (7 JAX-RS Resources + OpenAPI 3.1)"]
    C --> D["dtos/ (8 Immutable Records / API Contracts)"]
    C --> S["service/ (17 Business, Dispatch, Redis, AI & SSE Services)"]
    S --> R["repositories/ (9 Panache Repositories w/ Embedded Queries)"]
    R --> E["entities/ (15 JPA Entities & Enums, UUIDv7 PKs)"]
    S --> U["utils/ (11 Pure Algorithms: StateMachine, Hmac, ETA, Batching, Surge, UuidV7)"]
    S --> CFG["config/ (OpenApiConfig, JwtSecurityConfig, RedisKeys, RedisScripts, TomatoConfig)"]
    C -.-> ADV["advice/ (11 Exception Mappers -> Uniform ApiErrorResponse)"]
    S -.-> ADV
```

| Package | Files | Responsibility |
| --- | ---: | --- |
| `controllers/` | 7 | `AuthController`, `OrderController`, `RiderController`, `PaymentWebhookController`, `SupportController`, `OpsController`, `EvalController` — thin HTTP layer with Bean Validation, OpenAPI 3.1, and `@RunOnVirtualThread` on blocking I/O routes (`9` endpoints across `Order`, `Rider`, `PaymentWebhook`, and `Support` controllers) |
| `dtos/` | 8 | Request/response Java records (`ApiErrorResponse`, `OrderDtos`, `RiderDtos`, `PaymentDtos`, `SupportDtos`, `AuthDtos`, `OpsDtos`, `EvalDtos`) |
| `entities/` | 15 | JPA entities using application-assigned RFC 9562 `UUIDv7` keys plus domain enums (`OrderStatus`, `PaymentStatus`, `OfferStatus`, `DelayReason`, `Role`) |
| `repositories/` | 9 | Embedded JPQL/native queries returning narrow projection views so hot paths avoid full-entity hydration and repeated round trips |
| `service/` | 17 | Order lifecycle, async dispatch queue/worker/attempt, offer acceptance, rider locations, payment webhooks, SSE tracking hub, surge service, AI support (`AiCallGuard`, `OrderSupportTools`, `DelayClassifierService`), `RedisLuaExecutor` |
| `advice/` | 11 | Consistent `ApiErrorResponse` JSON mapping for validation, Jackson, JWT/auth (`401`/`403`), optimistic locks (`409`), transient DB/pool errors (`503` + `Retry-After: 1`), and fallback (`500`) |
| `config/` | 6 | `OpenApiConfig` (`extends Application`), `JwtSecurityConfig` (HS256), `RedisKeys` (single registry), `RedisScripts` (6 Lua scripts), `TomatoConfig`, `JacksonConfig` |
| `filter/` | 5 | `RequestCorrelationFilter` (`request_id`), `SecurityHeadersFilter`, `SseQueryTokenFilter`, `RateLimitFilter`, `CurrentActor` |
| `utils/` | 11 | Pure, unit-tested helpers: `UuidV7`, `OrderStateMachine`, `OrderAccessPolicy`, `HmacVerifier`, `EtaCalculator`, `RouteBatchingScorer`, `SurgeCalculator`, `ActiveOrderCoords`, `ParseUtils`, `PayloadHasher`, `JsonCodec` |

---

## 4. Core Flows & Algorithms

### 4.1 Order State Machine & Idempotent Creation

```mermaid
stateDiagram-v2
    [*] --> PLACED: POST /api/orders (Idempotency-Key)
    PLACED --> ACCEPTED: Restaurant / Admin (requires payment_status = SUCCEEDED)
    PLACED --> CANCELLED: Customer / Restaurant / Admin
    ACCEPTED --> READY: Restaurant / Admin (enqueues dispatch:orders)
    ACCEPTED --> CANCELLED: Restaurant / Admin
    READY --> PICKED_UP: Assigned Rider / Admin
    READY --> CANCELLED: Restaurant / Admin
    PICKED_UP --> DELIVERED: Assigned Rider / Admin (releases rider slot)
    DELIVERED --> [*]
    CANCELLED --> [*]
```

- **Idempotency (`POST /api/orders`)**: Requires `Idempotency-Key`. Stores `(actor_id, idempotency_key, request_hash, order_id)` in `idempotency_keys` (unique constraint).
  - Same key + same SHA-256 `request_hash` → replays the original order with header `Idempotency-Replayed: true`.
  - Same key + different payload hash → rejects with `409 IDEMPOTENCY_CONFLICT`.
  - Concurrent duplicate requests with the same key wait briefly (up to `2s`, holding no DB connection) and replay the winner's order (`200 OK`, `Idempotency-Replayed: true`).
- **Payment gate & auto-accept**: `payment.succeeded` atomically marks `payment_status = SUCCEEDED` and auto-transitions `PLACED → ACCEPTED` (recording history). Manual `POST /api/orders/{id}/status {"status": "ACCEPTED"}` on an already-paid `ACCEPTED` order is an idempotent `200 OK` no-op for `RESTAURANT`/`ADMIN`.

### 4.2 Async Dispatch Worker (Never Inside HTTP Request)

```mermaid
sequenceDiagram
    participant REST as Restaurant
    participant ORD as OrderService
    participant STR as Redis Stream (dispatch:orders)
    participant WRK as DispatchWorkerService (Virtual Threads)
    participant ATT as DispatchAttemptService
    participant KV as Valkey (GEO + Lua)
    participant DB as PostgreSQL

    REST->>ORD: POST /api/orders/{id}/status (READY)
    ORD->>DB: Update status = READY + history row
    ORD->>STR: XADD dispatch:orders (order_id, attempt=1)
    ORD-->>REST: 200 OK (returns immediately)
    STR->>WRK: XREADGROUP BLOCK 1s (bounded by Semaphore)
    WRK->>ATT: dispatchOrder (outside long DB lock)
    ATT->>KV: GEOSEARCH riders:geo (radii: 3, 6, 10, 20 km)
    ATT->>ATT: Score distance + RouteBatchingScorer + SurgeCalculator
    ATT->>KV: EVAL RESERVE_RIDER_OFFER (1 RTT atomic check+reserve)
    ATT->>DB: Insert dispatch_offer (PENDING, expires_at = +30s)
    ATT->>KV: SADD rider:pending_offers:{riderId} offerId
    Note over WRK,KV: 1s scheduler sweeps offer deadlines and re-enqueues expired or declined orders (max 10 attempts, then dispatch:dlq)
```

- Runs on a **bounded virtual-thread executor** (`DISPATCH_WORKER_CONCURRENCY=4` + `Semaphore`) with clean `ShutdownEvent` draining so Hibernate never closes `EntityManagerFactory` mid-attempt.
- Offers expire after `30s` (`DISPATCH_OFFER_TTL_SECONDS=30`). The `1s` sweeper commits DB `EXPIRED` updates **before** removing Redis deadlines (safe retry on DB errors). Unaccepted/declined orders re-enter `dispatch:retry_queue` (ZSET) and then `dispatch:orders`, expanding across `3, 6, 10, 20 km` (scanning up to `DISPATCH_MAX_CANDIDATES_PER_RADIUS=200` riders per radius, `DISPATCH_TRIED_TTL_SECONDS=300`) up to `DISPATCH_MAX_ATTEMPTS=10` before landing in `dispatch:dlq`.
- A DB-backed **`@Scheduled(every = "15s")` reconciler** (`reconcileStuckOrdersAndOffers`) self-heals stranded state without keeping Neon awake or hot-looping when idle:
  - Checks `riders:heartbeat` (`ZCOUNT`) and `dispatch:offer_deadlines` (`ZCARD`) first; when `0` riders are online and no deadlines exist (and the boot stale-offer sweep returned `0`), it performs **zero DB queries** so Neon Free can sleep.
  - When active, it expires any `PENDING` offer whose `expires_at <= now` (`FOR UPDATE SKIP LOCKED`) and cleans Redis, then scans `READY` orders with `rider_id IS NULL` and no live offer within `[now - DISPATCH_RECONCILE_MAX_AGE_SECONDS, now - DISPATCH_RECONCILE_STUCK_AFTER_SECONDS]` (`1800s` / `20s`) using a rolling `ready_at` cursor (no head-of-line starvation behind `LIMIT 50`) and a per-order `SET NX EX 60` cooldown (`dispatch:reconcile_cooldown:{orderId}`).

### 4.3 Five-Layer Double-Booking & Over-Capacity Defense

1. **Redis atomic reservation** (`RESERVE_RIDER_OFFER` Lua): Refuses if `dispatch:assigned:{orderId}` exists, rider was already tried, rider is offline/stale (`>= 60s`), or **`(active_orders + SCARD(rider:pending_offers)) >= capacity`**, then atomically adds `offerId` to `rider:pending_offers:{riderId}` in the same RTT.
2. **Strict `orders`-first lock ordering**: [OfferService.acceptOffer](./backend/src/main/java/com/tomato/service/OfferService.java) always locks/updates the single `orders` row *before* touching `riders`, serializing competing riders and eliminating AB/BA deadlocks.
3. **Atomic conditional SQL updates**:
   - `orders`: assigns rider only if `rider_id IS NULL AND status = 'READY'`.
   - `riders`: increments `active_orders` only if `active_orders < capacity` (also enforced by DB `CHECK (active_orders >= 0 AND active_orders <= capacity)`).
4. **PostgreSQL partial unique indexes**:
   - `uq_dispatch_offer_pending_order` (`V3`) on `dispatch_offers (order_id) WHERE status = 'PENDING'` — guarantees at most **one** live pending offer per order even under parallel dispatch workers.
   - `uq_dispatch_offer_accepted_order` (`V1`) on `dispatch_offers (order_id) WHERE status = 'ACCEPTED'` — mathematically prevents two accepted riders for one order.
   - `uq_dispatch_offer_pending_pair` (`V1`) on `dispatch_offers (order_id, rider_id) WHERE status = 'PENDING'`.
5. **Post-commit Redis sync** (`COMMIT_OFFER_ACCEPT` Lua): Marks `dispatch:assigned:{orderId}`, increments `active_orders`, removes deadline entry, clears `rider:pending_offers` for the winner and cancelled siblings, and caches active order coords for zero-DB ping tracking.

### 4.4 High-Frequency Rider Location Ingestion

- `POST /api/riders/{id}/location` (expected every `5s` per rider):
  - **Normal hot path = 1 Redis RTT, 0 Postgres queries**: Executes `PING_LOCATION` Lua (atomically writes `riders:geo`, `riders:heartbeat`, `rider:meta:{id}`, and `riders:dirty`).
  - Only on a cold cache miss (`-1`) does it read rider `capacity` once from Postgres and re-seed Redis.
  - If `active_orders > 0`, reads cached pickup/dropoff coords from `rider:active_coords:{riderId}`, computes dynamic ETA via `EtaCalculator.forOrder(...)`, and publishes to Redis Pub/Sub `track:order:{orderId}`.
- **Offline detection (`@Scheduled(every = "5s")`)**: Queries `riders:heartbeat` ZSET for scores `<= now - 60s` and calls `EVICT_OFFLINE_RIDER` Lua (re-checks score atomically so a fresh ping never gets clobbered), then batch-updates `online = false` in Postgres.
- **Batched Postgres flush (`@Scheduled(every = "30s")`)**: `SPOP riders:dirty 200` → chunked 1-RTT Lua `BATCH_HGETALL` (100 keys/call, 1 Redis connection) → single PostgreSQL `unnest()` batch update.

### 4.5 Realtime SSE Tracking & Dynamic ETA

- `GET /api/orders/{id}/track` streams `text/event-stream` (explicitly excluded from HTTP gzip compression in `application.yml` so events flush unbuffered).
- Supports both `Authorization: Bearer <jwt>` and `?token=<jwt>` (for browser `EventSource`).
- On connect, sends an initial `snapshot` event hydrated from DB + live Redis rider metadata, then subscribes to `track:order:{id}` via [TrackingHubService.java](./backend/src/main/java/com/tomato/service/TrackingHubService.java) (single shared Redis Pub/Sub fan-out to local `SseEventSink`s).
- `EtaCalculator.forOrder(...)` applies Haversine distance × `ETA_ROAD_FACTOR=1.35` ÷ `ETA_AVG_SPEED_KMH=25.0`, covering rider→pickup→dropoff before pickup and rider→dropoff after pickup.

### 4.6 Signed Payment Webhooks

- `POST /api/payments/webhook` reads raw `byte[]` (never re-serialized JSON) so HMAC-SHA256 matches the exact signed bytes.
- Verifies `X-Signature: t=<unix_seconds>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")>` in constant time and enforces `PAYMENT_WEBHOOK_MAX_SKEW_SECONDS=300` against replay attacks.
- Executes in a **single transaction** (`@Transactional(dontRollbackOn = ApiException.class)`) so audit rows in `payment_events` (unique `event_id`) commit atomically even when throwing `400`/`404`/`409` — zero nested `REQUIRES_NEW` connection holds.

### 4.7 Tool-Grounded AI Support & Ops Delay Classification

- `POST /api/support/ask` calls [OrderSupportAiService.java](./backend/src/main/java/com/tomato/service/OrderSupportAiService.java) with an **intentionally compact 3-line `@SystemMessage`** so small/fast models (`gemini-3.1-flash-lite`) reliably invoke `@Tool` methods (`OrderSupportTools`) and never hallucinate status, location, ETA, or delay reason.
- Protected by zero-dependency [AiCallGuard.java](./backend/src/main/java/com/tomato/service/AiCallGuard.java):
  - Fast-skips immediately when `AI_ENABLED=false` or `GEMINI_API_KEY` is blank.
  - Non-blocking `Semaphore` cap (`AI_MAX_CONCURRENT=4`).
  - Circuit breaker opens after `AI_FAILURE_THRESHOLD=3` consecutive failures (or immediately on `429` / `RESOURCE_EXHAUSTED` / quota errors), pausing `AI_COOLDOWN_SECONDS=60` before admitting **1 half-open probe**.
  - Falls back cleanly to a deterministic, DB-grounded response (exact same JSON shape) on timeout (`10s`), saturation, or open breaker.
- [DelayClassifierService.java](./backend/src/main/java/com/tomato/service/DelayClassifierService.java) classifies delays deterministically from timestamps, offer counts, and rider freshness for `GET /api/support/delays` (`ADMIN`).

### 4.8 Bonus Features

- **Route Batching (`RouteBatchingScorer`, O(1))**: When a rider already carries 1 active order (and `capacity >= 2`), compares both stop orderings (`P1→P2→D1→D2` vs `P1→P2→D2→D1`) against pickup detour (`<= 1.5 km`), dropoff detour (`<= 3.0 km`) or bearing cosine (`>= 0.35`), and added time (`<= 8 min`). Stores shared `batch_group_id` on `orders` and `dispatch_offers`.
- **Surge-Aware Assignment (`SurgeCalculator`, O(1))**: Quantizes demand into `0.025°` geo-cells (`surge:demand:{cell}`), computes multiplier tiers (`1.0x`, `1.25x`, `1.5x`, `2.0x`), and under surge (`>= 1.25x`) grants compatible batched riders a scoring discount (`batchBoostFactor=0.6`) so the fleet doubles effective throughput.
- **Rate Limiting (`RateLimitFilter`)**: Atomic 1-RTT Lua fixed-window limiter (`rl:{bucket}:{subject}`) returning `429 RATE_LIMITED` with `Retry-After`. Exempts health/docs/webhook/eval plus high-frequency zero-DB rider offer polling (`GET .../offers`) and offer accept/decline actions. Defaults per `60s`: `auth=20`, `orders=30` (`500` in eval `.env`), `location=60`, `support=10`, `default=300`.

---

## 5. Data Model & Redis Workload

### 5.1 PostgreSQL Schema (`V1` + `V2` + `V3` Flyway Migrations)

All primary keys are application-assigned **monotonic RFC 9562 `UUIDv7`**, enabling Hibernate JDBC insert batching (`statement-batch-size: 50`, `reWriteBatchedInserts=true`) and preventing random B-tree index page splits.

```mermaid
flowchart LR
    actors["actors (PK id)"]
    restaurants["restaurants (PK id)"]
    riders["riders (PK id)"]
    orders["orders (PK id)"]
    order_items["order_items (FK order_id)"]
    order_status_history["order_status_history (FK order_id)"]
    dispatch_offers["dispatch_offers (FK order_id, rider_id)"]
    payment_events["payment_events (UK event_id)"]
    idempotency_keys["idempotency_keys (UK actor_id, key)"]
    delay_classifications["delay_classifications (FK order_id)"]

    actors -->|"1 to 0..1"| restaurants
    actors -->|"1 to 0..1"| riders
    actors -->|"customer_id"| orders
    restaurants -->|"fulfills"| orders
    riders -->|"delivers"| orders
    orders -->|"contains"| order_items
    orders -->|"logs"| order_status_history
    orders -->|"offered via"| dispatch_offers
    riders -->|"receives"| dispatch_offers
    orders -->|"created by"| idempotency_keys
    orders -->|"paid by"| payment_events
    orders -->|"classified as"| delay_classifications
```

| Table | Key Columns & Constraints |
| --- | --- |
| `actors` | `id` (PK), `email` (UK), `role` (`CUSTOMER`/`RESTAURANT`/`RIDER`/`ADMIN`) |
| `restaurants` | `id` (PK/FK → `actors`), `name`, `lat`, `lng` |
| `riders` | `id` (PK/FK → `actors`), `capacity` (`> 0`), `active_orders` (`CHECK 0..capacity`), `online`, `last_lat`, `last_lng`, `last_seen_at`, `version` |
| `orders` | `id` (PK), `customer_id`, `restaurant_id`, `rider_id` (nullable), `status`, `payment_status`, `total`, pickup/dropoff coords, timestamps, `batch_group_id`, `surge_multiplier`, `version` |
| `order_items` | `id` (PK), `order_id` (FK → `orders`), `name`, `quantity`, `unit_price`, `line_total` |
| `order_status_history` | `id` (PK), `order_id` (FK → `orders`), `from_status`, `to_status`, `actor_id`, `actor_role`, `reason`, `created_at` |
| `dispatch_offers` | `id` (PK), `order_id` (FK), `rider_id` (FK), `status`, `distance_km`, `expires_at`, `batch_group_id`, `route_detour_km`, `surge_multiplier`, partial UKs (`V1` accepted, `V1` pair, `V3` pending order) |
| `idempotency_keys` | `id` (PK), `actor_id`, `idempotency_key` (UK pair), `request_hash`, `order_id` (FK), `created_at` |
| `payment_events` | `id` (PK), `event_id` (UK), `event_type`, `order_id` (FK), `amount`, `signature_timestamp`, `payload_json`, `status`, `processed_at` |
| `delay_classifications` | `id` (PK), `order_id` (UK/FK → `orders`), `reason_code`, `explanation`, `minutes_delayed`, `classified_at` |

#### Full Column-Level Schema (`V1` + `V2` + `V3`)

Source files: [V1__init_schema.sql](./backend/src/main/resources/db/migration/V1__init_schema.sql) · [V2__bonus_batching_and_surge.sql](./backend/src/main/resources/db/migration/V2__bonus_batching_and_surge.sql) · [V3__unique_pending_offer_per_order.sql](./backend/src/main/resources/db/migration/V3__unique_pending_offer_per_order.sql)

```sql
-- 1. actors
id            UUID PRIMARY KEY
email         VARCHAR(255) UNIQUE
password_hash VARCHAR(255)
role          VARCHAR(32) NOT NULL CHECK (role IN ('CUSTOMER', 'RESTAURANT', 'RIDER', 'ADMIN'))
display_name  VARCHAR(255) NOT NULL
created_at    TIMESTAMPTZ NOT NULL DEFAULT NOW()

-- 2. restaurants
id         UUID PRIMARY KEY REFERENCES actors (id) ON DELETE CASCADE
name       VARCHAR(255) NOT NULL
lat        DOUBLE PRECISION NOT NULL CHECK (lat BETWEEN -90 AND 90)
lng        DOUBLE PRECISION NOT NULL CHECK (lng BETWEEN -180 AND 180)
created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()

-- 3. riders
id            UUID PRIMARY KEY REFERENCES actors (id) ON DELETE CASCADE
capacity      INT NOT NULL CHECK (capacity > 0)
active_orders INT NOT NULL DEFAULT 0 CHECK (active_orders >= 0 AND active_orders <= capacity)
online        BOOLEAN NOT NULL DEFAULT FALSE
last_lat      DOUBLE PRECISION
last_lng      DOUBLE PRECISION
last_seen_at  TIMESTAMPTZ
version       BIGINT NOT NULL DEFAULT 0

-- 4. orders (incl. V2 batching & surge columns)
id               UUID PRIMARY KEY
customer_id      UUID NOT NULL REFERENCES actors (id)
restaurant_id    UUID NOT NULL REFERENCES restaurants (id)
rider_id         UUID REFERENCES riders (id)
status           VARCHAR(32) NOT NULL CHECK (status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED'))
payment_status   VARCHAR(32) NOT NULL DEFAULT 'PENDING' CHECK (payment_status IN ('PENDING', 'SUCCEEDED', 'FAILED'))
total            NUMERIC(12, 2) NOT NULL CHECK (total >= 0)
pickup_lat       DOUBLE PRECISION NOT NULL CHECK (pickup_lat BETWEEN -90 AND 90)
pickup_lng       DOUBLE PRECISION NOT NULL CHECK (pickup_lng BETWEEN -180 AND 180)
dropoff_lat      DOUBLE PRECISION NOT NULL CHECK (dropoff_lat BETWEEN -90 AND 90)
dropoff_lng      DOUBLE PRECISION NOT NULL CHECK (dropoff_lng BETWEEN -180 AND 180)
cancel_reason    TEXT
placed_at        TIMESTAMPTZ NOT NULL DEFAULT NOW()
paid_at          TIMESTAMPTZ
accepted_at      TIMESTAMPTZ
ready_at         TIMESTAMPTZ
assigned_at      TIMESTAMPTZ
picked_up_at     TIMESTAMPTZ
delivered_at     TIMESTAMPTZ
cancelled_at     TIMESTAMPTZ
updated_at       TIMESTAMPTZ NOT NULL DEFAULT NOW()
version          BIGINT NOT NULL DEFAULT 0
batch_group_id   UUID                                      -- V2
surge_multiplier NUMERIC(4, 2) NOT NULL DEFAULT 1.00       -- V2

-- 5. order_items
id         UUID PRIMARY KEY
order_id   UUID NOT NULL REFERENCES orders (id) ON DELETE CASCADE
name       VARCHAR(255) NOT NULL
quantity   INT NOT NULL CHECK (quantity > 0)
unit_price NUMERIC(12, 2) NOT NULL CHECK (unit_price >= 0)
line_total NUMERIC(12, 2) NOT NULL CHECK (line_total >= 0)

-- 6. order_status_history
id          UUID PRIMARY KEY
order_id    UUID NOT NULL REFERENCES orders (id) ON DELETE CASCADE
from_status VARCHAR(32)
to_status   VARCHAR(32) NOT NULL CHECK (to_status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED'))
actor_id    UUID
actor_role  VARCHAR(32)
reason      TEXT
created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW()

-- 7. dispatch_offers (incl. V2 batching & surge columns)
id               UUID PRIMARY KEY
order_id         UUID NOT NULL REFERENCES orders (id) ON DELETE CASCADE
rider_id         UUID NOT NULL REFERENCES riders (id)
status           VARCHAR(32) NOT NULL CHECK (status IN ('PENDING', 'ACCEPTED', 'DECLINED', 'EXPIRED', 'CANCELLED'))
distance_km      DOUBLE PRECISION NOT NULL DEFAULT 0
expires_at       TIMESTAMPTZ NOT NULL
created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW()
responded_at     TIMESTAMPTZ
batch_group_id   UUID                                      -- V2
route_detour_km  DOUBLE PRECISION NOT NULL DEFAULT 0       -- V2
surge_multiplier NUMERIC(4, 2) NOT NULL DEFAULT 1.00       -- V2

-- 8. idempotency_keys
id              UUID PRIMARY KEY
actor_id        UUID NOT NULL
idempotency_key VARCHAR(255) NOT NULL
request_hash    CHAR(64) NOT NULL
order_id        UUID NOT NULL REFERENCES orders (id) ON DELETE CASCADE
created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
UNIQUE (actor_id, idempotency_key)

-- 9. payment_events
id                  UUID PRIMARY KEY
event_id            VARCHAR(255) NOT NULL UNIQUE
event_type          VARCHAR(128) NOT NULL
order_id            UUID REFERENCES orders (id) ON DELETE SET NULL
amount              NUMERIC(12, 2)
signature_timestamp BIGINT NOT NULL
payload_json        TEXT NOT NULL
status              VARCHAR(32) NOT NULL
processed_at        TIMESTAMPTZ NOT NULL DEFAULT NOW()

-- 10. delay_classifications
id              UUID PRIMARY KEY
order_id        UUID NOT NULL UNIQUE REFERENCES orders (id) ON DELETE CASCADE
reason_code     VARCHAR(64) NOT NULL
explanation     TEXT NOT NULL
minutes_delayed DOUBLE PRECISION NOT NULL DEFAULT 0
classified_at   TIMESTAMPTZ NOT NULL DEFAULT NOW()
```

#### Indexes & Concurrency Invariants

| Index | Table | Columns / Filter | Purpose |
| --- | --- | --- | --- |
| `uq_dispatch_offer_pending_order` (`V3`) | `dispatch_offers` | `(order_id) WHERE status = 'PENDING'` | At most **1 live pending offer per order** under parallel workers |
| `uq_dispatch_offer_accepted_order` (`V1`) | `dispatch_offers` | `(order_id) WHERE status = 'ACCEPTED'` | Physically prevents **double assignment** |
| `uq_dispatch_offer_pending_pair` (`V1`) | `dispatch_offers` | `(order_id, rider_id) WHERE status = 'PENDING'` | No duplicate pending offers to the same rider |
| `idx_dispatch_offers_rider_pending` | `dispatch_offers` | `(rider_id, status, expires_at)` | Fast rider offer inbox lookup |
| `idx_dispatch_offers_order_status` | `dispatch_offers` | `(order_id, status)` | Fast offer stats & sibling cancellation |
| `idx_orders_status_placed` | `orders` | `(status, placed_at)` | Ops queries & reconciler support |
| `idx_orders_rider_status` | `orders` | `(rider_id, status) WHERE rider_id IS NOT NULL` | Active orders per rider |
| `idx_orders_customer_placed` | `orders` | `(customer_id, placed_at DESC)` | Customer order history |
| `idx_orders_restaurant_status` | `orders` | `(restaurant_id, status)` | Restaurant queue |
| `idx_orders_batch_group` (`V2`) | `orders` | `(batch_group_id) WHERE batch_group_id IS NOT NULL` | Paired 2-order route lookup |
| `idx_order_items_order` | `order_items` | `(order_id)` | Fast item hydration |
| `idx_order_history_order_created` | `order_status_history` | `(order_id, created_at)` | Timeline audit |
| `idx_delay_classifications_time` | `delay_classifications` | `(classified_at DESC)` | Ops delay feed |

### 5.2 Complete Redis (Valkey 8.1) Workload Registry

Registry source of truth: [RedisKeys.java](./backend/src/main/java/com/tomato/config/RedisKeys.java).

| Key / Pattern | Data Structure | Complexity | TTL | Workload Purpose |
| --- | --- | --- | --- | --- |
| `riders:geo` | Sorted Set (GEO) | `O(log N)` add / `GEOSEARCH` | Persistent (evicted on 60s silence) | Live online rider coordinates for nearest-rider dispatch |
| `riders:heartbeat` | Sorted Set | `O(log N)` | Persistent (evicted on 60s silence) | Last ping epoch ms for `5s` offline sweep |
| `riders:dirty` | Set | `O(1)` `SADD` / `SPOP` | Cleared every `30s` | Dirty rider IDs queued for batched Postgres `unnest()` flush |
| `rider:meta:{id}` | Hash | `O(1)` | `1h` (`300s` once offline & idle) | Live `lat`, `lng`, `last_seen_ms`, `heading`, `speed_kmh`, `online`, `capacity`, `active_orders` |
| `rider:active_orders:{id}` | Set | `O(1)` | `1h` | Active order IDs assigned to a rider |
| `rider:active_coords:{id}` | Hash | `O(1)` | `1h` | Encoded `status\|pLat\|pLng\|dLat\|dLng` for zero-DB ping ETA & batching |
| `rider:pending_offers:{id}` | Set | `O(1)` `SCARD` | Offer lifecycle | Zero-DB fast path for `GET /api/riders/{id}/offers` |
| `dispatch:orders` | Stream | `O(1)` `XADD` / `XREADGROUP` | `MAXLEN ~ 2000` (soft trim `~500` at `>=70%`) | Primary bounded async dispatch queue (safe on `25 MB` `noeviction` Valkey) |
| `dispatch:dlq` | Stream | `O(1)` | `MAXLEN ~ 500` (soft trim `~100` at `>=70%`) | Bounded dead-letter queue for orders exhausting `DISPATCH_MAX_ATTEMPTS` |
| `dispatch:offer_deadlines` | Sorted Set | `O(log N)` | Removed on accept/decline/expire | `offerId:orderId:riderId` scored by `expires_at` ms |
| `dispatch:retry_queue` | Sorted Set | `O(log N)` | Removed when promoted | Delayed retries back onto `dispatch:orders` |
| `dispatch:offer:{offerId}` | String | `O(1)` | `30s` | Fast existence lock for active offer |
| `dispatch:tried:{orderId}` | Set | `O(1)` | `300s` (deleted on terminal state) | Riders already offered this order |
| `dispatch:assigned:{orderId}` | String | `O(1)` | `1h` (shrunk to `300s` on terminal state) | Fast guard preventing re-dispatch after assignment |
| `idem:order:{actorId}:{key}` | String | `O(1)` | `1h` (purged at `>=85%`) | Disposable L1 idempotency cache over Postgres `idempotency_keys` |
| `dispatch:reconcile_cooldown:{orderId}` | String | `O(1)` | `60s` | Per-order reconciler backoff preventing duplicate re-queue spam |
| `track:order:{orderId}` | Pub/Sub | `O(subscribers)` | Ephemeral | Live status & location fan-out to SSE clients |
| `surge:demand:{cellKey}` | Set / Counter | `O(1)` | `300s` window | Demand-side geo-cell tracking for surge multipliers |
| `rl:{bucket}:{subject}` | String counter | `O(1)` | `60s` window | Fixed-window rate limiter counters |

**Safe Memory Hygiene (No `FLUSHDB`, No `allkeys-lru`):** [RedisHygieneService.java](./backend/src/main/java/com/tomato/service/RedisHygieneService.java) polls `INFO memory` every `60s` (`0` DB queries). At **`>= 70%`** memory it trims `dispatch:orders` (`~500`) and `dispatch:dlq` (`~100`). At **`>= 85%`** it additionally deletes **only** disposable L1 cache keys (`idem:order:*`, `dispatch:tried:*`, and offline/idle `rider:meta:*`). Live coordination keys (`riders:geo`, `riders:heartbeat`, `rider:pending_offers:*`, `rider:active_orders:*`, `rider:active_coords:*`, `dispatch:offer_deadlines`, `dispatch:offer:*`) are never evicted.

### 5.3 Server-Side Atomic Lua Scripts

Registry source of truth: [RedisScripts.java](./backend/src/main/java/com/tomato/config/RedisScripts.java). Every script runs in **1 network round trip** with zero TOCTOU race windows:

1. `PING_LOCATION` — Writes GEO, heartbeat ZSET, dirty SET, and metadata HASH atomically; returns `-1` on cold miss only.
2. `RESERVE_RIDER_OFFER` — Checks unassigned + untried + online + fresh + `(active + pending) < capacity`, then records tried/deadline/offer/pending reservation atomically.
3. `COMMIT_OFFER_ACCEPT` — Sets `dispatch:assigned`, increments `active_orders`, clears deadline/offer lock, adds to `rider:active_orders`.
4. `RELEASE_RIDER_SLOT` — Removes order from `rider:active_orders` and `rider:active_coords`, safely decrements `active_orders` (never below `0`).
5. `EVICT_OFFLINE_RIDER` — Removes rider from GEO & heartbeat only if heartbeat score is still `<= cutoffMs` (prevents racing with a fresh ping) and shrinks `rider:meta` TTL to `300s` when `active_orders <= 0`.
6. `RATE_LIMIT_CHECK` — Atomic `INCR` + `EXPIRE` + `TTL` self-healing counter.
7. `SEED_RIDER_META_BATCH` — Seeds rider metadata hashes in 1 RTT per chunk (`100`/call) without pool fan-out.
8. `BATCH_HGETALL` — Fetches multiple rider metadata hashes in 1 RTT per chunk (`100`/call, 1 Redis connection).

---

## 6. Build, CI/CD, Security & Sizing

- **Native Docker Build ([backend/Dockerfile](./backend/Dockerfile))**:
  - Multi-stage build on `ubi10-quarkus-mandrel-builder-image:jdk-25` → `ubi10-quarkus-micro-image:2.0` (`227 MB` final image, non-root UID `1001`).
  - Build flags: `-O2` (configurable via `NATIVE_OPT_LEVEL`), `-R:MaxHeapSize=256m`, `-R:MinHeapSize=64m`, `--initialize-at-run-time=com.tomato.utils.UuidV7`, `-Dio.netty.maxDirectMemory=67108864`.
- **Backend CI/CD ([ci-native-docker.yml](./.github/workflows/ci-native-docker.yml))**:
  - Job 1: `Unit Tests (JDK 25)` — runs `71` unit tests on every push/PR touching `backend/**`.
  - Job 2: `Build, Verify & Push Native Image` (`timeout-minutes: 25`) — BuildKit `.m2` cache mount, `NATIVE_BUILD_XMX=8g`, GHA cache `mode=min`, starts an ephemeral `redis:8-alpine` + `512 MB` native container verifying `/q/health/live`, `/q/health/ready` (`PONG`), `/q/openapi`, `/docs/`, `401` JSON reflection, memory usage, and clean SIGTERM logs before pushing to Docker Hub (`:latest` and `:<short-sha>`).
- **Connection Pool Safety on Render Key Value Free (`50` max connections)**:
  - `REDIS_MAX_POOL_SIZE=12` (with `2` Pub/Sub/overhead connections) → during zero-downtime rolling deploys, `2 × (12 + 2) = 28 << 50`.
- **Security Controls**:
  - HS256 JWT (`smallrye-jwt`) with BCrypt password hashing (`BcryptUtil`) and role checks (`@RolesAllowed`).
  - Constant-time HMAC-SHA256 webhook verification with `300s` replay window.
  - `SecurityHeadersFilter`, `RequestCorrelationFilter` (`X-Request-Id`), uniform `ApiErrorResponse` (never leaks stack traces).
  - OpenAPI 3.1 generated via `OpenApiConfig extends Application` (`GET /q/openapi`, Swagger UI at `GET /docs/`).

---

## 7. Architectural Decision Matrix

| Decision | Chosen Approach | Alternative Rejected | Why Chosen |
| --- | --- | --- | --- |
| **Deployment unit** | Single modular Quarkus 4 native binary | Multi-microservice fleet | Simpler ops, zero internal RPC latency, fits free tier easily |
| **Runtime** | Mandrel 25 native on UBI 10 Micro | Standard JVM container | `227 MB` image, `1.5s` boot, `~21 MiB` idle vs `200–350+ MiB` JVM baseline |
| **Realtime transport** | SSE (`text/event-stream`) + Redis Pub/Sub | WebSocket | One-way tracking fits SSE natively, auto-reconnects in `EventSource`, works cleanly through HTTP proxies |
| **Queue** | Redis Streams (`dispatch:orders`) + Retry ZSET + DLQ | RabbitMQ / Kafka / in-memory queue | Zero extra infrastructure (shares Valkey), durable consumer groups, survives restarts |
| **Redis host** | Render Key Value Free (`Valkey 8.1.13`) | Upstash Free (`500k` cmd/mo) | Unlimited commands; avoids hitting monthly cap from idle `XREADGROUP`/sweeper loops (`~8.8M`/mo) |
| **Primary keys** | Application-assigned `UUIDv7` | DB `BIGSERIAL` / `IDENTITY` / random `UUIDv4` | Unlocks Hibernate JDBC insert batching and keeps B-tree inserts sequential |
| **Double-booking lock** | Redis Lua + `orders`-first SQL lock + partial unique index | Distributed Redlock only | Survives Redis restarts; database invariants remain absolute truth |
| **AI resilience** | Zero-dependency `AiCallGuard` + deterministic fallback | Heavy resilience framework / unguarded LLM calls | Zero native-image bloat, fast `10s` timeout, protects quota on `429` |
| **Keep-alive** | Cloudflare Worker `*/10` min → `/q/health/live` | Pinging `/q/health/ready` | Keeps Render awake without waking Neon or opening idle Redis connections |
| **Frontend hosting** | SolidJS static SPA on GitHub Pages | SSR Node server on Render | Free, fast global CDN, independent deploy lifecycle |

---

## 8. Path Beyond Free Tier (50k+ Orders/Day Scale-Up)

*The single-node Render Free native image (`0.1 vCPU`, `512 MB`) already cleared `1,000/100` (`4.30 orders/s` = `~371,500 orders/day` flat ceiling, `~93k–124k orders/day` with 3–4× peak headroom) with `0` errors. Beyond free-tier limits:*

1. **Multi-replica backend**: Already stateless — Redis Pub/Sub fans SSE events across pods, Redis Streams load-balance dispatch workers across consumer names, and Postgres partial unique indexes enforce correctness globally.
2. **Database & Valkey tiers**: Move Neon to always-on compute with read replicas for ops analytics, and upgrade Valkey memory/connection limits with AOF/RDB persistence enabled.
3. **Rate limiting & eval**: Keep `EVAL_MODE_ENABLED=false` outside automated grading; raise `RATE_LIMIT_ORDERS` or shard evaluator runs across multiple customer actors.
4. **Observability**: Add OpenTelemetry tracing/Prometheus metrics scraped from Quarkus Micrometer and alert on `dispatch:dlq` depth and `AiCallGuard` open-breaker events.
