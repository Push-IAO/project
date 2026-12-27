# Tomato Dispatch API

Real-time food delivery order lifecycle, asynchronous dispatch worker, high-frequency rider location ingestion, live SSE tracking with dynamic ETA, signed payment webhooks, route batching, surge-aware assignment, rate limiting, and tool-grounded AI support.

## Architecture

```mermaid
flowchart LR
    C["Customer / Restaurant / Rider / Evaluator"] --> API["Quarkus 4 Native API (Render Free, 512 MB)"]
    API --> PG["Neon PostgreSQL (Pooled)"]
    API --> KV["Render Key Value / Valkey 8.1 (Singapore, noeviction)"]
    API --> AI["Gemini API via LangChain4j (AiCallGuard)"]
    W["Cloudflare Worker Cron (*/10 min)"] -->|"GET /q/health/live"| API
```

## Live Console Screenshots

![Tomato Dispatch — Desktop Hero, Nocturnal Map & Live Order Inspector](./docs/screenshots/desktop-dispatch.png)

| Interactive Guide & Proof Band | Built-In Documentation Library (`#/docs`) | Mobile View (`390px`) |
| --- | --- | --- |
| ![Interactive Guide and Metrics Band](./docs/screenshots/desktop-guide-metrics.png) | ![Built-In Documentation Library](./docs/screenshots/desktop-docs.png) | ![Mobile Dispatch View](./docs/screenshots/mobile-dispatch.png) |

## Project Structure

```text
.
├── backend/              # Quarkus 4 (Java 25, Mandrel 25 native) API, dispatch worker & SSE gateway
├── keepalive-worker/     # Cloudflare Worker (10-min cron pinging /q/health/live)
├── frontend/             # SolidJS + Tailwind CSS v4 live dispatch console (GitHub Pages via Actions)
├── mobile/               # Expo SDK 58 + NativeWind v4 mobile app (1-to-1 replica + Android auto-updater)
├── .github/
│   ├── workflows/        # Native Docker CI, GitHub Pages deploy & Android/iOS GitHub Releases
│   ├── ISSUE_TEMPLATE/   # Bug report, feature request & blank issue option
│   └── PULL_REQUEST_TEMPLATE.md
├── ARCHITECTURE.md       # Detailed system, backend, Redis/DB, CI/CD & frontend architecture
├── BACKEND_DECISIONS.md  # Backend issues/fixes log, benchmarks & unique design decisions
├── METRICS.md            # Verified live test, native footprint & 100/100–1,200/100 simulator metrics
├── CODE_OF_CONDUCT.md
├── CONTRIBUTING.md
├── LICENSE
├── SECURITY.md
└── .env.example
```

## Key Links & Docs

- **Live Frontend (GitHub Pages)**: https://push-iao.github.io/project/
- **Mobile App Downloads (Android APK + iOS IPA / Simulator)**: https://github.com/Push-IAO/project/releases/latest
- **Mobile App Guide & Self-Update Flow**: [mobile/README.md](./mobile/README.md)
- **Live API Base URL**: https://tomato-backend-latest.onrender.com
- **Live Swagger UI**: https://tomato-backend-latest.onrender.com/docs/
- **Live OpenAPI 3.1 Spec**: https://tomato-backend-latest.onrender.com/q/openapi
- **Live Health Probes**: `/q/health/live` (liveness) · `/q/health/ready` (Neon DB + Valkey `PONG`)
- **Live Keep-Alive Cron (`*/10 min`)**: https://tomato-keepalive-worker.pushpakmjaiswal.workers.dev
- **System Architecture & Planned Frontend**: [ARCHITECTURE.md](./ARCHITECTURE.md)
- **Live Benchmarks & Metrics (`100/100`–`1,200/100`, native)**: [METRICS.md](./METRICS.md)
- **Backend Issues, Fixes & Unique Decisions**: [BACKEND_DECISIONS.md](./BACKEND_DECISIONS.md)
- **Backend API, SSE protocol & test guide**: [backend/README.md](./backend/README.md)
- **Swagger UI**: `GET /docs`
- **OpenAPI 3 Spec**: `GET /q/openapi`
- **Cloudflare Keep-Alive Worker**: [keepalive-worker/README.md](./keepalive-worker/README.md)
- **CI/CD Native Docker Hub Workflow**: [.github/workflows/ci-native-docker.yml](./.github/workflows/ci-native-docker.yml)
- **CI/CD Mobile Release Workflow (Android + iOS)**: [.github/workflows/release-mobile.yml](./.github/workflows/release-mobile.yml)

## Quick Highlights

- **Order API & Idempotency**: `POST /api/orders` (`Idempotency-Key`), `GET /api/orders/{id}`, `POST /api/orders/{id}/status` (`PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED` + cancellation rules).
- **Async Dispatch Worker**: Driven by bounded Redis Streams (`dispatch:orders`, `MAXLEN ~ 2000`, never inside the HTTP request) on a bounded virtual-thread pool with `V3` single live pending offer/order, pending-offer capacity reservation, `30s` offer TTL, `1s` deadline sweeper, `15s` idle-gated DB reconciler (skips DB/re-queueing when `0` riders are online, rolling cursor, `60s` cooldown, `1800s` max age), `NOGROUP` auto-recovery, retry ZSET, DLQ (`MAXLEN ~ 500`), and expanding radii.
- **Safe Automatic Valkey Hygiene**: `@Scheduled(every = "60s")` `RedisHygieneService` checks `INFO memory` (`1` RTT, `0` DB queries) — softly trims streams at `>= 70%` and purges only disposable L1 cache keys (`idem:order:*`, `dispatch:tried:*`, offline/idle `rider:meta:*`) at `>= 85%`. Never invokes `FLUSHDB` or touches live coordination state.
- **Verified Live Scale (Render Free `0.1 vCPU`, `512 MB`)**: Cleared cumulative **`100/100 → 1,200/100`** (`7,800` orders, **`7,794` delivered / `99.92%`**, **`0` errors**, **`0` double-booking**, **`0` over-capacity**, Valkey peak `4.84M / 25.00M`). See [METRICS.md](./METRICS.md).
- **High-Frequency Rider Locations**: `POST /api/riders/{id}/location` (1-RTT Lua `PING_LOCATION` into Redis GEO/HASH/ZSET; 60s silence → offline; batched Postgres `unnest()` flush).
- **Realtime Tracking (SSE)**: `GET /api/orders/{id}/track` (`Authorization: Bearer <jwt>` or `?token=<jwt>`).
- **Signed Payment Webhooks**: `POST /api/payments/webhook` with `X-Signature: t=<unix_seconds>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")>` (default eval secret: `whsec_aiopen_r2_test`); auto-accepts `PLACED → ACCEPTED` while keeping manual `ACCEPTED` idempotent (`200 OK`).
- **AI Support & Ops Delay Classification**: `POST /api/support/ask` (LangChain4j Gemini `@Tool` lookups protected by `AiCallGuard` circuit breaker + concurrency cap + `10s` timeout + deterministic fallback) and `GET /api/support/delays` (`ADMIN`).
- **Eval Hook**: `POST /api/eval/actors` (enabled via `EVAL_MODE_ENABLED=true`).
- **Bonus Features**: Route batching (`batch_group_id`), surge-aware assignment (`GET /api/ops/surge`), and atomic Lua Redis rate limiting (`429 RATE_LIMITED`).
- **Mobile App & In-App Self-Update**: Expo SDK 58 + NativeWind v4 mobile replica in [`mobile/`](./mobile/) with download cards directly on the web console (`#download`). On Android, every CI release triggers a local push notification + in-app **Update Now** popup that streams the new APK with progress, validates signing certificates, and launches the Android package installer in place (`FileProvider` + `REQUEST_INSTALL_PACKAGES`). See [mobile/README.md](./mobile/README.md).

## Key design answers
**No double assignment:** Redis reserves a rider slot atomically. Postgres then
assigns only if the order is READY with no rider, and the rider is under capacity.
Unique indexes allow one pending and one accepted offer per order.

**Late accept:** an offer lasts 30s. A later accept gets 409 OFFER_UNAVAILABLE.
The order is queued again for dispatch.

**Location scaling:** rider pings are handled in Redis, which keeps them fast.
Next step: split location data by city.

## Build & Test

```powershell
cd backend
.\mvnw.cmd test package -B '-Dmaven.compiler.showDeprecation=true' '-Dmaven.compiler.compilerArgs=-Xlint:unchecked'
```

See [backend/README.md](./backend/README.md) for live integration tests, race tests, the 200-order/100-rider load simulator, and Docker native builds.

## Community, Security & Content Reporting

- **Code of Conduct**: [CODE_OF_CONDUCT.md](./CODE_OF_CONDUCT.md)
- **Contributing**: [CONTRIBUTING.md](./CONTRIBUTING.md)
- **License**: [MIT License](./LICENSE)
- **Security Policy**: [SECURITY.md](./SECURITY.md)
- **Issue Templates**: [.github/ISSUE_TEMPLATE/](./.github/ISSUE_TEMPLATE/) (blank issues enabled)
- **Pull Request Template**: [.github/PULL_REQUEST_TEMPLATE.md](./.github/PULL_REQUEST_TEMPLATE.md)
- **Content Reports**: Repository admins accept content reports privately at [pushpakmjaiswal@gmail.com](mailto:pushpakmjaiswal@gmail.com).
