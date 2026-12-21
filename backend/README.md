# tomato-backend

Real-time food delivery & dispatch backend built with **Quarkus 4.0.2.1 (Java 25, GraalVM native)**, **Neon PostgreSQL** (Flyway + Panache), **Redis**, and **Quarkus LangChain4j (Gemini)**.

## Module Layout

```text
src/main/java/com/tomato/
├── advice/        # Global JAX-RS ExceptionMappers (single ApiErrorResponse format)
├── config/        # ConfigMapping, HS256 JWT setup, OpenAPI, Jackson, Redis keys & Lua scripts
├── controllers/   # REST APIs & SSE tracking endpoint
├── dtos/          # Validated Java record DTOs
├── entities/      # JPA entities using application-assigned UUIDv7 keys for JDBC batching
├── filter/        # Correlation ID, SSE ?token= auth adapter, security headers, CurrentActor
├── repositories/  # Panache repositories with embedded single-round-trip JPQL/native SQL
├── service/       # Order lifecycle, Redis Streams dispatch worker, location, SSE hub, payments, AI tools
└── utils/         # UUIDv7, HMAC-SHA256 verifier, OrderStateMachine, Haversine ETA, SHA-256 hasher
```

## API & OpenAPI Documentation

- **Swagger UI**: `http://localhost:8080/docs`
- **OpenAPI JSON/YAML**: `http://localhost:8080/q/openapi`

### Core Endpoints
| Method | Path | Auth | Notes |
|---|---|---|---|
| `POST` | `/api/auth/register` | Public | Register `CUSTOMER`, `RESTAURANT`, or `RIDER` |
| `POST` | `/api/auth/login` | Public | Returns HS256 Bearer JWT |
| `POST` | `/api/orders` | `CUSTOMER` / `ADMIN` | Requires `Idempotency-Key` header; returns `id`, `status`, `total` |
| `GET` | `/api/orders/{id}` | Owner / Assigned Rider / `ADMIN` | Returns order JSON with live rider location & ETA |
| `POST` | `/api/orders/{id}/status` | Role-gated | Enforces `PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED` (+ `CANCELLED`) |
| `GET` | `/api/orders/{id}/track` | Owner / Assigned Rider / `ADMIN` | **SSE** stream (`Authorization: Bearer` or `?token=<jwt>`) |
| `POST` | `/api/riders/{id}/location` | `RIDER` (self) / `ADMIN` | 5s GPS ping ingested into Redis GEO; 60s silence → offline |
| `GET` | `/api/riders/{id}/offers` | `RIDER` (self) / `ADMIN` | Returns `{"offers": [{"offer_id", "order_id", ...}]}` |
| `POST` | `/api/riders/{id}/offers/{offerId}/accept` | `RIDER` (self) / `ADMIN` | Atomic accept within capacity & 30s TTL |
| `POST` | `/api/riders/{id}/offers/{offerId}/decline` | `RIDER` (self) / `ADMIN` | Decline & re-enqueue order |
| `POST` | `/api/payments/webhook` | HMAC `X-Signature` | Idempotent; gates `PLACED → ACCEPTED` on `payment_status = SUCCEEDED` |
| `POST` | `/api/support/ask` | Order participant / `ADMIN` | LangChain4j Gemini with compact prompt & real `@Tool` lookups + delay reason |
| `GET` | `/api/support/delays` | `ADMIN` | Recent classified order delays for ops |
| `GET` | `/api/ops/surge?lat=&lng=` | `ADMIN` | Live zone demand, available riders, and surge multiplier |
| `POST` | `/api/eval/actors` | Public when `EVAL_MODE_ENABLED=true` | Provision eval riders, restaurants, customers with tokens |

## Bonus Features
- **Route Batching (2 orders / 1 rider)**: `RouteBatchingScorer` pairs a second `READY` order onto a rider holding 1 active order when pickup detour, dropoff alignment/bearing, and added detour minutes fit thresholds — linking both orders with a shared `batch_group_id`.
- **Surge-Aware Assignment**: `SurgeService` tracks `READY` order demand per ~2.5 km geo cell in Redis (`surge:demand:{cell}` ZSET) vs. live riders in radius, computing `1.00x`–`2.00x` multipliers that boost compatible batching during spikes and persist on offers/orders.
- **Rate Limiting**: `RateLimitFilter` enforces atomic 1-RTT Redis Lua fixed-window limits per route bucket (`auth` 20/min, `orders` 30/min, `location` 30/min, `support` 10/min, `default` 120/min), returning `429 RATE_LIMITED` + `Retry-After` + `X-RateLimit-*` headers (fails open on Redis blips; exempts `/q/health*`, `/docs*`, `/q/openapi*`, `/api/payments/webhook`, `/api/eval/*`).

## Realtime Tracking Protocol (SSE)

Connect via `GET /api/orders/{id}/track` with either:
- `Authorization: Bearer <jwt>` header, or
- `?token=<jwt>` query parameter (for browser `EventSource`).

Event types emitted (`Content-Type: text/event-stream`):
- `snapshot`: sent immediately on connect with current order state, rider coords, and ETA.
- `status`: emitted on payment success, rider assignment, or order status transition.
- `location`: emitted on every ping from the assigned rider with recalculated ETA.
- `: keepalive`: SSE comment emitted every 15s to prevent idle proxy timeouts.

Connections close cleanly after a terminal event (`DELIVERED` or `CANCELLED`).

## Payment Webhook Signing

Header format:
```text
X-Signature: t=<unix_seconds>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")>
```
Default secret configured via `PAYMENT_WEBHOOK_SECRET=whsec_aiopen_r2_test`.

## Redis vs. PostgreSQL Workload Split

- **Redis**:
  - `GEO` (`riders:geo`), `HASH` (`rider:meta:{id}`), `ZSET` (`riders:heartbeat`) for 5s pings & 60s offline sweeps.
  - `STREAM` (`dispatch:orders`, group `dispatch-workers`, DLQ `dispatch:dlq`) for async dispatch (never inside HTTP requests).
  - `ZSET` (`dispatch:offer_deadlines`) + `STRING` (`dispatch:offer:{id}`) for 30s offer timeout sweeps.
  - `SET` (`dispatch:tried:{orderId}`) for excluded riders per order.
  - Lua scripts (`EVALSHA`) for atomic ping ingestion, rider capacity reservation, and offline eviction.
  - Pub/Sub (`track:order:*`) for multi-instance SSE fan-out.
- **PostgreSQL (Neon)**:
  - Source of truth for `actors`, `restaurants`, `riders`, `orders`, `order_items`, `order_status_history`, `dispatch_offers`, `idempotency_keys`, `payment_events`, and `delay_classifications`.
  - Application-assigned **UUIDv7** keys enable Hibernate JDBC insert batching (`statement-batch-size=50`, `reWriteBatchedInserts=true`).
  - Partial unique indexes & conditional `UPDATE`s guarantee at most one accepted rider per order and `active_orders <= capacity`.

> **Flyway on Neon**: Run migrations using the **unpooled** Neon URL (`JDBC_DATABASE_URL_UNPOOLED`), then run runtime traffic against the **pooled** URL (`JDBC_DATABASE_URL`) with `prepareThreshold=0`.

## Build, Test, and Run

```powershell
# Run unit & smoke tests
.\mvnw.cmd test -B

# Run live integration & dispatch race tests (Neon test branch + Docker Redis 8 + Gemini)
.\mvnw.cmd test -B '-Dgroups=live' '-Dsurefire.excludedGroups='
.\mvnw.cmd test -B '-Dtest=LiveDispatchRaceIntegrationTest' '-Dgroups=live' '-Dsurefire.excludedGroups='

# Run G2 load simulator (defaults: 200 orders, 100 moving riders, signed webhooks, SSE sample)
node scripts/simulate_load.mjs --base-url http://localhost:8080 --orders 200 --riders 100 --ping-interval-ms 5000

# Dev mode
.\mvnw.cmd quarkus:dev

# JVM package
.\mvnw.cmd package -DskipTests

# GraalVM native executable
$env:JAVA_HOME = $env:GRAALVM_HOME
.\mvnw.cmd package -Dnative -DskipTests
```
