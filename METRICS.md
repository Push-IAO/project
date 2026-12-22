# Tomato Dispatch — Live Test & Benchmark Metrics

All numbers below are **exact, verified outputs** captured during real runs against PostgreSQL (Neon), Redis/Valkey (`Valkey 8.1.13` on Render Key Value / `redis:8-alpine` in Docker), and the Mandrel 25 native image. Nothing is estimated or extrapolated.

For architecture details see [ARCHITECTURE.md](./ARCHITECTURE.md); for root causes and engineering fixes see [BACKEND_DECISIONS.md](./BACKEND_DECISIONS.md).

---

## 1. Load Simulator Progression (`200/100` → Native `50/50` → `300/100`)

| Run | Target / Commit | Orders | Riders | Delivered | Errors | Double-Booking | Over-Capacity | Webhook p50 | Offers p50 | Elapsed |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| **Baseline** | Local JVM + Neon + Redis (pre-`075b58a`) | 200 | 100 | `47` | `36` | `0` | `0` | `5,533.9 ms` | `193.4 ms` | `169.06 s` |
| **Post-perf pass** | Local JVM + Neon + Redis (`075b58a`) | 200 | 100 | `109` | `9` | `0` | `0` | `1,000 ms` | `9.3 ms` | — |
| **Native 512 MB smoke/load** | Docker `ubi10-micro` `227 MB` (`e999408`) | 50 | — | `50` | `0` | `0` | `0` | — | — | — |
| **Pre-deploy full eval sim** | Local JVM → Neon `test` + Singapore Valkey `8.1.13` TLS (`7448afe`) | **300** | **100** | **`235`** | **`0`** | **`0`** | **`0`** | **`837.5 ms`** | **`289.5 ms`**\* | `250.52 s` |

\* *Note on latency*: The `300/100` run was executed from a local laptop over cross-region TLS to **Singapore** Render Key Value (`~200–300 ms` RTT per hop). Once the backend runs inside Render **Singapore** next to `tomato-redis`, internal Redis RTT drops to `<1 ms`.

---

## 2. Full `300 Orders / 100 Riders` Breakdown (`7448afe`)

Command:
```powershell
node backend/scripts/simulate_load.mjs --base-url http://127.0.0.1:18082 --orders 300 --riders 100 --ping-interval-ms 5000 --drain-timeout-ms 120000
```

Environment: `DB_ACTIVE=true`, `EVAL_MODE_ENABLED=true`, `RATE_LIMIT_ENABLED=true`, `RATE_LIMIT_ORDERS=500`, `RATE_LIMIT_LOCATION=60`, `RATE_LIMIT_DEFAULT=300`, `DISPATCH_STREAM_MAXLEN=10000`, `DISPATCH_DLQ_MAXLEN=2000`, `V3` unique pending offer index active, pending-offer capacity enforced atomically in Lua.

### Throughput & Invariants

| Metric | Value | Notes |
| --- | ---: | --- |
| `ordersCreated` | `300` | `100%` created with unique `Idempotency-Key` |
| `ordersPaid` | `300` | `100%` signed HMAC webhooks processed (auto-accept `PLACED → ACCEPTED`) |
| `ordersAcceptedByRest` | `300` | `100%` idempotent `ACCEPTED → ACCEPTED` returned `200 OK` |
| `ordersReady` | `300` | `100%` enqueued asynchronously to `dispatch:orders` |
| `riderPings` | `1,500` | All `100` riders tracked (`riders_tracked: 100`) |
| `offersSeen` | `237` | Across `1,400` offer polls (`0` HTTP `429` responses) |
| `offersAccepted` | `235` | `2` offers expired before polling caught them |
| `ordersPickedUp` | `235` | `100%` of accepted orders |
| `ordersDelivered` | `235` | `100%` of accepted orders within `120 s` drain window |
| `sseEvents` | `29` | Live tracking stream verified |
| `errors` | **`0`** | `error_samples: []` |
| `double_booking_violations` | **`0`** | Enforced by Lua + `orders`-first lock + `V1`/`V3` partial unique indexes |
| `over_capacity_violations` | **`0`** | Enforced by Lua `(active + pending) < cap` + conditional SQL + DB `CHECK` |

### End-to-End Latency Percentiles (Laptop → Neon & Singapore Valkey TLS)

| Operation | Count | p50 (ms) | p95 (ms) | p99 (ms) |
| --- | ---: | ---: | ---: | ---: |
| `evalActors` | 1 | `12,616.4` | `12,616.4` | `12,616.4` |
| `orders` (`POST /api/orders`) | 300 | `1,709.4` | `4,391.4` | `12,761.2` |
| `webhook` (`POST /api/payments/webhook`) | 300 | `837.5` | `1,279.5` | `1,786.8` |
| `status` (`POST /api/orders/{id}/status`) | 1,070 | `1,262.0` | `2,756.5` | `3,305.4` |
| `location` (`POST /api/riders/{id}/location`) | 1,500 | `572.4` | `1,070.3` | `1,764.4` |
| `offers` (`GET /api/riders/{id}/offers`) | 1,400 | `289.5` | `644.1` | `1,295.6` |
| `accept` (`POST .../offers/{offerId}/accept`) | 237 | `2,222.5` | `3,962.3` | `4,344.9` |

---

## 3. Baseline `200 / 100` Breakdown (Pre-`075b58a` Comparison)

Captured before single-tx webhooks, connection-free dispatch, `rider:pending_offers` fast path, and virtual-thread dispatch workers:

| Operation | Count | p50 (ms) | p95 (ms) | p99 (ms) |
| --- | ---: | ---: | ---: | ---: |
| `evalActors` | 1 | `1,739.1` | `1,739.1` | `1,739.1` |
| `orders` | 200 | `1,591.7` | `3,165.0` | `5,096.2` |
| `webhook` | 200 | `5,533.9` | `8,537.9` | `9,131.6` |
| `status` | 428 | `1,252.8` | `5,008.8` | `5,290.8` |
| `location` | 400 | `10.4` | `118.8` | `152.8` |
| `offers` | 1,200 | `193.4` | `2,402.8` | `5,037.4` |
| `accept` | 94 | `785.0` | `3,055.5` | `5,734.1` |

*(Baseline ran against **local** Docker Redis — hence `location p50 = 10.4 ms` — while the `300/100` run ran against remote Singapore Valkey over TLS. Compare `errors: 36 → 0`, `ordersPaid: 169 → 300`, `delivered: 47 → 235`, and `webhook p50: 5,533.9 ms → 837.5 ms`.)*

---

## 4. Native Docker & Managed Infrastructure Footprint

| Resource | Measured Value | Target Free-Tier Limit |
| --- | --- | --- |
| Native Docker image (`ubi10-micro`) | **`227 MB`** | — |
| Native boot time (`512 MB` container) | **`1.5 s`** (`1.173 s` in offline-DB CI verify) | — |
| Native RAM (idle) | **`20.95 MiB`** | `512 MB` Render Free |
| Native RAM (post-load) | **`72.82 MiB`** | `512 MB` Render Free |
| Native graceful SIGTERM shutdown | **`2.6 s`** (`0.005 s` idle) | — |
| Render Key Value (`Valkey 8.1.13`) RAM post-suite | **`1.50 MB`** | `25 MB` Free |
| Render Key Value active clients post-suite | **`1`** (`28` peak during rolling deploy) | `50` max connections |
| Idle background Redis commands (pre-cleanup) | **`~8.8M / month`** (`102` cmds / `30 s`) | Unlimited on Valkey (exceeds Upstash `500k`) |

---

## 5. Automated Test Suite Results

| Suite | Result | What It Covers |
| --- | --- | --- |
| **Offline Unit Tests** (JDK 25) | **`56 / 56`** *(0 warnings)* | State machine, HMAC, UUIDv7, ETA, batching, surge, `AiCallGuard`, `OrderAccessPolicy`, `ParseUtils`, `ActiveOrderCoords`, `DelayClassifierService`, exception mappers, filters, `RateLimitFilter` exemptions & limits, `PaymentWebhookService` auto-accept, `OrderService` idempotent `ACCEPTED`, `DispatchQueueService` `MAXLEN ~`, `RESERVE_RIDER_OFFER` Lua contract |
| **`LiveBonusFeaturesIntegrationTest`** | **`2 / 2`** | Route batching (`batch_group_id`) & surge-aware scoring |
| **`LiveDispatchRaceIntegrationTest`** | **`8 / 8`** | `V3` single pending offer, 8-way `atomicAssignRider`, capacity=2 under 6 orders, pending offers counting toward capacity, parallel dispatch workers, duplicate accept retries, concurrent duplicate `POST /orders`, ping/sweep race |
| **`LiveEndToEndIntegrationTest`** | **`8 / 8`** | Full order → webhook auto-accept → idempotent `ACCEPTED` → dispatch → SSE → offline eviction → AI support |
| **`LiveRateLimitIntegrationTest`** | **`1 / 1`** | `429 RATE_LIMITED` headers + health/webhook exemptions |

---

## 6. Reproduction Commands

```powershell
# 1. Offline unit tests + compile warning check + package
Set-Location e:\project\backend
.\mvnw.cmd test package -B '-Dmaven.compiler.showDeprecation=true' '-Dmaven.compiler.compilerArgs=-Xlint:unchecked'

# 2. Live integration suite (requires Neon test DB + Valkey/Redis env vars)
.\mvnw.cmd test -B '-Dgroups=live' '-Dsurefire.excludedGroups='

# 3. Load simulator (against local or deployed Render URL)
node scripts/simulate_load.mjs --base-url <TARGET_URL> --orders 300 --riders 100 --ping-interval-ms 5000 --drain-timeout-ms 120000
```
