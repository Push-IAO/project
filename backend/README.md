# tomato-backend

Real-time food delivery & dispatch backend built with **Quarkus 4.0.2.1 (Java 25, Mandrel 25 native)**, **Neon PostgreSQL** (Flyway + Panache), **Render Key Value (Valkey 8.1 / Redis-compatible)**, and **Quarkus LangChain4j (Gemini)**.

> See [ARCHITECTURE.md](../ARCHITECTURE.md) for full system/data/Redis/CI diagrams and planned SolidJS hosting, [METRICS.md](../METRICS.md) for `200/100` & `300/100` simulator results, and [BACKEND_DECISIONS.md](../BACKEND_DECISIONS.md) for every issue fixed and unique backend design choice.

## Module Layout

```text
src/main/java/com/tomato/
├── advice/        # Global JAX-RS ExceptionMappers (single ApiErrorResponse format + transient 503 mapping)
├── config/        # ConfigMapping, HS256 JWT setup, OpenAPI, Jackson 3, Redis keys & Lua scripts
├── controllers/   # REST APIs & SSE tracking endpoint (full MicroProfile OpenAPI annotations)
├── dtos/          # Validated Java record DTOs (@RegisterForReflection on codec/tool/error records)
├── entities/      # JPA entities using application-assigned UUIDv7 keys for JDBC batching
├── filter/        # Correlation ID, SSE ?token= auth adapter, RateLimitFilter, security headers, CurrentActor
├── repositories/  # Panache repositories with embedded single-round-trip JPQL/native SQL
├── service/       # Order lifecycle, virtual-thread dispatch worker, location, SSE hub, payments, AiCallGuard & tools
└── utils/         # UUIDv7, HMAC-SHA256, OrderStateMachine, OrderAccessPolicy, EtaCalculator, ParseUtils, ActiveOrderCoords
```

## API & OpenAPI Documentation

- **Swagger UI**: `http://localhost:8080/docs`
- **OpenAPI 3 Spec**: `http://localhost:8080/q/openapi`

### Endpoints by Tag

| Tag | Method | Path | Auth | Notes |
|---|---|---|---|---|
| **Auth** | `POST` | `/api/auth/register` | Public | Register `CUSTOMER`, `RESTAURANT`, or `RIDER` (`201`) |
| **Auth** | `POST` | `/api/auth/login` | Public | Returns HS256 Bearer JWT (`200`) |
| **Orders** | `POST` | `/api/orders` | `CUSTOMER` / `ADMIN` | Requires `Idempotency-Key`; returns `id`, `status`, `total` (`201` / `200` replay) |
| **Orders** | `GET` | `/api/orders/{id}` | Owner / Rider / `ADMIN` | Order JSON with live rider location & ETA |
| **Orders** | `POST` | `/api/orders/{id}/status` | Role-gated | Enforces `PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED` (+ `CANCELLED`) |
| **Orders** | `GET` | `/api/orders/{id}/track` | Owner / Rider / `ADMIN` | **SSE** stream (`Authorization: Bearer` or `?token=<jwt>`) |
| **Riders** | `POST` | `/api/riders/{id}/location` | `RIDER` (self) / `ADMIN` | 5s GPS ping via Lua `PING_LOCATION`; 60s silence → offline |
| **Riders** | `GET` | `/api/riders/{id}/offers` | `RIDER` (self) / `ADMIN` | Zero-DB Redis fast path; returns `{"offers": [{"offer_id", "order_id", ...}]}` |
| **Riders** | `POST` | `/api/riders/{id}/offers/{offerId}/accept` | `RIDER` (self) / `ADMIN` | Atomic accept within capacity & 30s TTL |
| **Riders** | `POST` | `/api/riders/{id}/offers/{offerId}/decline` | `RIDER` (self) / `ADMIN` | Decline & re-enqueue order |
| **Payments** | `POST` | `/api/payments/webhook` | HMAC `X-Signature` | Single-tx idempotent; auto-accepts `PLACED → ACCEPTED` on `payment.succeeded` (manual `ACCEPTED` stays idempotent `200`) |
| **Support** | `POST` | `/api/support/ask` | Order participant / `ADMIN` | LangChain4j Gemini `@Tool` lookups + `AiCallGuard` + deterministic fallback |
| **Ops** | `GET` | `/api/support/delays` | `ADMIN` | Recent classified order delays |
| **Ops** | `GET` | `/api/ops/surge?lat=&lng=` | `ADMIN` | Live zone demand, available riders, and surge multiplier |
| **Eval** | `POST` | `/api/eval/actors` | Public if `EVAL_MODE_ENABLED=true` | Provision eval riders, restaurants, customers with tokens |

## Key Environment Variables

| Variable | Default | Purpose |
|---|---|---|
| `DB_ACTIVE` | `false` | Set `true` in production/live tests (uses `start-offline: true` so boot never fails on DNS/cold DB) |
| `JDBC_DATABASE_URL` | localhost | Neon **pooled** URL (`prepareThreshold=0`, `reWriteBatchedInserts=true`) |
| `DB_POOL_MAX` / `DB_POOL_MIN` / `DB_POOL_INITIAL` | `25` / `0` / `0` | Agroal pool sizing (lazy connect on first query) |
| `REDIS_URL` | `redis://localhost:6379` | Render Key Value **Internal Key Value URL** on Render (`maxmemory-policy: noeviction`) |
| `REDIS_MAX_POOL_SIZE` | `12` | Safe for Render Key Value Free (`50` max connections, incl. rolling deploys) |
| `DISPATCH_WORKER_CONCURRENCY` | `4` | Bounded virtual-thread dispatch workers |
| `DISPATCH_STREAM_MAXLEN` / `DISPATCH_DLQ_MAXLEN` | `2000` / `500` | Approximate `MAXLEN ~` cap keeping `25 MB` `noeviction` Valkey bounded |
| `DISPATCH_MAX_CANDIDATES_PER_RADIUS` / `DISPATCH_TRIED_TTL_SECONDS` | `200` / `300` | Max riders scanned per radius (via chunked 1-RTT Lua) and `dispatch:tried` TTL |
| `DISPATCH_RECONCILE_STUCK_AFTER_SECONDS` / `DISPATCH_RECONCILE_BATCH_SIZE` | `20` / `50` | `15s` DB reconciler threshold & rolling-cursor page limit rescuing DLQ/PEL/stale offers |
| `DISPATCH_RECONCILE_COOLDOWN_SECONDS` / `DISPATCH_RECONCILE_MAX_AGE_SECONDS` | `60` / `1800` | Per-order `SET NX EX` cooldown and max `READY` age window (reconciler skips DB when idle / skips re-queueing with `0` online riders) |
| `REDIS_HYGIENE_ENABLED` / `REDIS_HYGIENE_SOFT_PCT` / `REDIS_HYGIENE_HARD_PCT` | `true` / `70` / `85` | Safe `60s` Valkey memory-pressure guard (`XTRIM` at soft %, purge L1 cache keys only at hard % — never `FLUSHDB`) |
| `RIDER_META_TTL_SECONDS` / `IDEMPOTENCY_TTL_SECONDS` / `ASSIGNED_TTL_SECONDS` | `3600` / `3600` / `3600` | Right-sized Free-tier TTLs (shrunk to `300s` when rider goes offline or order completes/cancels) |
| `JWT_SECRET` | *(required in prod)* | HS256 signing key (`>= 32` bytes); startup rejects blank/placeholder values outside `%dev`/`%test` |
| `EVAL_MODE_ENABLED` | `false` | Enables `POST /api/eval/actors` |
| `PAYMENT_WEBHOOK_SECRET` | `whsec_aiopen_r2_test` | HMAC-SHA256 webhook verification secret |
| `RATE_LIMIT_ENABLED` | `true` | Atomic Lua Redis rate limiter (`orders=30` / `500` in eval `.env`, `location=60`, `default=300`; offer polling/accept/decline exempt) |
| `GEMINI_API_KEY` / `GEMINI_MODEL` | blank / `gemini-3.1-flash-lite` | Google AI Gemini credentials |
| `GEMINI_TIMEOUT` | `10s` | Per-call timeout before `AiCallGuard` records failure |
| `AI_ENABLED` / `AI_MAX_CONCURRENT` / `AI_FAILURE_THRESHOLD` / `AI_COOLDOWN_SECONDS` | `true` / `4` / `3` / `60` | `AiCallGuard` circuit breaker (fast-opens immediately on `429`/quota errors) |
| `NATIVE_OPT_LEVEL` / `NATIVE_BUILD_XMX` | `-O2` / `4g` (`8g` in CI) | Mandrel 25 native build tuning |

## Realtime Tracking Protocol (SSE)

Connect via `GET /api/orders/{id}/track` using either `Authorization: Bearer <jwt>` or `?token=<jwt>` (for browser `EventSource`).

Events (`Content-Type: text/event-stream`):
- `snapshot`: sent immediately on connect with current order state, rider coords, and ETA.
- `status`: emitted on payment success, rider assignment, or status transition.
- `location`: emitted on assigned rider pings with recalculated ETA.
- `: keepalive`: SSE comment emitted every 15s.

Closes cleanly after terminal events (`DELIVERED` or `CANCELLED`).

## Payment Webhook Signing

```text
X-Signature: t=<unix_seconds>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")>
```

## Redis / Valkey vs. PostgreSQL Workload Split

- **Valkey / Redis**: `GEO` (`riders:geo`), `HASH` (`rider:meta:{id}`, `rider:active_coords:{id}`), `ZSET` (`riders:heartbeat`, `dispatch:offer_deadlines`, `dispatch:retry_queue`, `surge:demand:{cell}`), `SET` (`dispatch:tried:{orderId}`, `rider:pending_offers:{id}`, `riders:dirty`), `STRING` (`dispatch:assigned:{orderId}`, `dispatch:reconcile_cooldown:{orderId}`, `idem:order:{actorId}:{key}`), `STREAM` (`dispatch:orders` `MAXLEN ~ 2000`, `dispatch:dlq` `MAXLEN ~ 500`), Pub/Sub (`track:order:*`), and 1-RTT Lua scripts (`EVALSHA`). Managed safely by `RedisHygieneService` (`60s` `INFO memory` guard — never `FLUSHDB`).
- **PostgreSQL (Neon)**: Durable source of truth with application-assigned **UUIDv7** keys (`statement-batch-size=50`, `reWriteBatchedInserts=true`), partial unique indexes, and `orders`-first row locking.

> **Flyway on Neon**: Apply `V1__init_schema.sql`, `V2__bonus_batching_and_surge.sql`, and `V3__unique_pending_offer_per_order.sql` using the **unpooled** Neon URL (already applied on `production` and `test`; keep `FLYWAY_MIGRATE_AT_START=false` on Render), then serve runtime traffic against the **pooled** URL.

## Build, Test, and Run

```powershell
# Offline unit tests + package (zero deprecation / unchecked warnings)
.\mvnw.cmd test package -B '-Dmaven.compiler.showDeprecation=true' '-Dmaven.compiler.compilerArgs=-Xlint:unchecked'

# Live integration & dispatch race tests (Neon test + Render Key Value Valkey 8.1 + Gemini)
.\mvnw.cmd test -B '-Dgroups=live' '-Dsurefire.excludedGroups='

# G2 load simulator (200 orders, 100 moving riders)
node scripts/simulate_load.mjs --base-url http://localhost:8080 --orders 200 --riders 100 --ping-interval-ms 5000

# Docker native image (Mandrel 25 on UBI 10 Micro, ~227 MB)
docker build -t tomato-backend:native .
```

Native images are built, verified in a 512 MB container, and pushed to Docker Hub automatically by [../.github/workflows/ci-native-docker.yml](../.github/workflows/ci-native-docker.yml).
