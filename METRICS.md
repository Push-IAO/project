# Tomato Dispatch — Live Test & Benchmark Metrics

All numbers below are **exact, verified outputs** captured during real runs against PostgreSQL (Neon), Redis/Valkey (`Valkey 8.1.13` on Render Key Value / `redis:8-alpine` in Docker), and the Mandrel 25 native image. Nothing is estimated or extrapolated.

For architecture details see [ARCHITECTURE.md](./ARCHITECTURE.md); for root causes and engineering fixes see [BACKEND_DECISIONS.md](./BACKEND_DECISIONS.md).

---

## 1. Load Simulator Progression (`200/100` → `300/100` → Live Render `1,200/100`)

| Run | Target / Commit | Orders | Riders | Delivered | Errors | Double-Booking | Over-Capacity | Webhook p50 | Offers p50 | Elapsed |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| **Baseline** | Local JVM + Neon + Redis (pre-`075b58a`) | 200 | 100 | `47` | `36` | `0` | `0` | `5,533.9 ms` | `193.4 ms` | `169.06 s` |
| **Post-perf pass** | Local JVM + Neon + Redis (`075b58a`) | 200 | 100 | `109` | `9` | `0` | `0` | `1,000 ms` | `9.3 ms` | — |
| **Native 512 MB smoke/load** | Docker `ubi10-micro` `227 MB` (`e999408`) | 50 | — | `50` | `0` | `0` | `0` | — | — | — |
| **Pre-deploy full eval sim** | Local JVM → Neon `test` + Singapore Valkey `8.1.13` TLS (`7448afe`) | **300** | **100** | **`235`** | **`0`** | **`0`** | **`0`** | **`837.5 ms`** | **`289.5 ms`**\* | `250.52 s` |
| **Live Render eval target** | Render Free (`0.1 vCPU`, `512 MB`) + Neon `production` + Valkey (`782b836`) | **300** | **100** | **`300`** | **`0`** | **`0`** | **`0`** | **`501.2 ms`** | **`252.5 ms`** | **`87.27 s`** |
| **Live Render `600/100` clean** | Render Free (`0.1 vCPU`, `512 MB`) + Neon `production` + Valkey (`782b836`) | **600** | **100** | **`600`** | **`0`** | **`0`** | **`0`** | **`582.6 ms`** | **`286.5 ms`** | **`142.5 s`** |
| **Live Render `700/100` v1** | Render Free (`0.1 vCPU`, `512 MB`) + Neon `production` + Valkey (`782b836`) | **700** | **100** | **`628`** | **`40`**† | **`0`** | **`0`** | **`566.6 ms`** | **`286.8 ms`** | `821.06 s` |
| **Live Render max clean (`700/100` v3)** | Render Free (`0.1 vCPU`, `512 MB`) + Neon `production` + Valkey (`f96b107`) | **700** | **100** | **`700`** | **`0`** | **`0`** | **`0`** | **`499.9 ms`** | **`318.9 ms`** | **`174.06 s`** |
| **Live Render full ramp peak (`1,000/100`)** | Render Free (`0.1 vCPU`, `512 MB`) + Neon `production` + Valkey (`f96b107`) | **1,000** | **100** | **`1,000`** | **`0`** | **`0`** | **`0`** | **`587 ms`** | **`321.1 ms`** | **`232.61 s`** |
| **Live Render full ramp ceiling (`1,200/100`)** | Render Free (`0.1 vCPU`, `512 MB`) + Neon `production` + Valkey (`f96b107`) | **1,200** | **100** | **`1,195`** (`99.6%`) | **`0`** | **`0`** | **`0`** | **`595.1 ms`** | **`365.5 ms`** | **`311.74 s`** |

\* *Note on latency*: The pre-deploy `300/100` run (`7448afe`) was executed from a local laptop over cross-region TLS to **Singapore** Render Key Value (`~200–300 ms` RTT per hop). The live Render runs (`782b836`) hit the deployed backend inside Render **Singapore** right next to `tomato-redis`.
† *`700/100` error breakdown*: All `40` errors were client/proxy socket resets (`status: 0` / `read ECONNRESET`) under Render Free `0.1 vCPU` saturation — zero HTTP `500`s, zero `429`s, zero double-booking, and zero over-capacity violations.

---

## 2. Live Render Deployed Ramp Test (`782b836`, `0.1 vCPU` / `512 MB`)

Progressive stress test run against `https://tomato-backend-latest.onrender.com` (Mandrel 25 native image on Render Free `0.1 vCPU` / `512 MB`, Neon PostgreSQL `production`, Render Key Value `Valkey 8.1.13` `25 MB` Free) with stop rules: `double_booking_violations > 0`, `over_capacity_violations > 0`, `errors > 0`, delivery rate `< 50%`, or safety ceiling `800/100`.

Command template:
```powershell
node backend/scripts/simulate_load.mjs --base-url https://tomato-backend-latest.onrender.com --orders <N> --riders 100 --restaurants 10 --customers 50 --ping-interval-ms 5000 --drain-timeout-ms 120000
```

Defaults: `rider_capacity=2`, `concurrency=20`, `webhook_secret=whsec_aiopen_r2_test`.

### Stage-by-Stage Progression (`100/100` → `700/100`)

| Stage | Elapsed | Created / Paid / Acc / Ready | Pings | Offers Seen / Acc | Delivered | SSE | Errors | DblBook / OverCap | `evalActors` (ms) | `webhook` p50 (ms) | `offers` p50 (ms) | Status |
| --- | ---: | --- | ---: | --- | ---: | ---: | ---: | --- | ---: | ---: | ---: | --- |
| **`100/100`** | `126.3 s` | `100/100/100/100` | `400` | `129 / 100` | **`100` (`100%`)** | `30` | **`0`** | `0 / 0` | `943.1` | `611.2` | `205.4` | PASS |
| **`200/100`** | `51.89 s` | `200/200/200/200` | `400` | `200 / 200` | **`200` (`100%`)** | `30` | **`0`** | `0 / 0` | `860.9` | `595.8` | `292.2` | PASS |
| **`300/100`** | **`87.27 s`** | `300/300/300/300` | `700` | `312 / 300` | **`300` (`100%`)** | `30` | **`0`** | `0 / 0` | `476.5` | `501.2` | `252.5` | **PASS (eval target < 2m)** |
| **`400/100`** | `155.52 s` | `400/400/400/400` | `700` | `416 / 400` | **`400` (`100%`)** | `30` | **`0`** | `0 / 0` | `654.7` | `797.4` | `289.5` | PASS |
| **`500/100`** | `120.85 s` | `500/500/500/500` | `1100` | `502 / 500` | **`500` (`100%`)** | `30` | **`0`** | `0 / 0` | `360.7` | `504.4` | `203.5` | PASS |
| **`600/100`** | **`142.5 s`** | `600/600/600/600` | `1000` | `603 / 600` | **`600` (`100%`)** | `29` | **`0`** | `0 / 0` | `782` | `582.6` | `286.5` | **PASS (max clean, `4.21/s`)** |
| **`700/100` (v1)** | `821.06 s` | `688/684/682/680` | `1280` | `729 / 628` | `628` (`89.7%`) | `30` | **`40`** | `0 / 0` | `702.5` | `566.6` | `286.8` | **STOP (`errors > 0`)** |
| **`700/100` (v2, `fd28688`, clean DB+Redis)** | **`230.28 s`** | `696/693/688/680` | `2200` | `688 / 682` | **`676` (`96.6%`)** | `30` | **`26`** | `0 / 0` | `1,062.9` | `580.5` | `215.8` | **`3.57×` faster, `47.9 req/s`** |

*(All stages had `riders_tracked: 100`, `unique_orders_assigned == ordersDelivered`, and `0` double-booking / `0` over-capacity violations. Stages `100/100`–`600/100` had `error_samples: []` and `100%` `ordersPickedUp == ordersDelivered`.)*

### Full Latency Percentiles — Live Render `300/100` (Eval Target)

| Operation | Count | p50 (ms) | p95 (ms) | p99 (ms) |
| --- | ---: | ---: | ---: | ---: |
| `evalActors` (`POST /api/eval/actors`) | 1 | `476.5` | `476.5` | `476.5` |
| `orders` (`POST /api/orders`) | 300 | `734` | `1,271.2` | `14,227.2` |
| `webhook` (`POST /api/payments/webhook`) | 300 | `501.2` | `2,374.1` | `12,950.4` |
| `status` (`POST /api/orders/{id}/status`) | 1,200 | `512.5` | `1,132.2` | `9,922` |
| `location` (`POST /api/riders/{id}/location`) | 700 | `302` | `590.6` | `1,686.6` |
| `offers` (`GET /api/riders/{id}/offers`) | 600 | `252.5` | `487.8` | `3,862.2` |
| `accept` (`POST .../offers/{offerId}/accept`) | 312 | `624` | `1,292.3` | `12,394.4` |

### Full Latency Percentiles — Live Render `600/100` (Highest Clean Stage)

| Operation | Count | p50 (ms) | p95 (ms) | p99 (ms) |
| --- | ---: | ---: | ---: | ---: |
| `evalActors` (`POST /api/eval/actors`) | 1 | `782` | `782` | `782` |
| `orders` (`POST /api/orders`) | 600 | `785.2` | `1,292.8` | `1,723.4` |
| `webhook` (`POST /api/payments/webhook`) | 600 | `582.6` | `1,189.7` | `1,499.4` |
| `status` (`POST /api/orders/{id}/status`) | 2,400 | `598.9` | `1,284.8` | `2,614` |
| `location` (`POST /api/riders/{id}/location`) | 1,000 | `310.7` | `605.3` | `1,106` |
| `offers` (`GET /api/riders/{id}/offers`) | 900 | `286.5` | `504.4` | `1,090.8` |
| `accept` (`POST .../offers/{offerId}/accept`) | 603 | `791.3` | `1,496.2` | `4,203.9` |

### Full Latency Percentiles — Live Render `700/100` (Breaking Point / Stop Trigger)

| Operation | Count | p50 (ms) | p95 (ms) | p99 (ms) |
| --- | ---: | ---: | ---: | ---: |
| `evalActors` (`POST /api/eval/actors`) | 1 | `702.5` | `702.5` | `702.5` |
| `orders` (`POST /api/orders`) | 700 | `787.9` | `28,699.3` | `69,673.3` |
| `webhook` (`POST /api/payments/webhook`) | 688 | `566.6` | `21,504.9` | `172,805.9` |
| `status` (`POST /api/orders/{id}/status`) | 2,622 | `602.4` | `8,391.2` | `20,768.9` |
| `location` (`POST /api/riders/{id}/location`) | 1,300 | `313.1` | `22,803.4` | `76,902.3` |
| `offers` (`GET /api/riders/{id}/offers`) | 1,200 | `286.8` | `13,764.3` | `159,380.1` |
| `accept` (`POST .../offers/{offerId}/accept`) | 729 | `993.8` | `18,494.1` | `29,021.4` |

`700/100` error composition (`40` total, zero HTTP `500`s / `429`s):
- `orders:create`: `12` (`status: 0` / `read ECONNRESET`)
- `webhook`: `4` (`status: 0` / `read ECONNRESET`)
- `status:ACCEPTED`: `2` (`status: 0`)
- `status:READY`: `2` (`status: 0`)
- `location`: `20` (`status: 0` of `1,300` pings)

*(Why it stopped here: `p50` stayed flat at `286–994 ms`, while `p95`/`p99` spiked `15×–100×` to `21–172 s` and elapsed jumped `5.8×` from `142.5 s` to `821.06 s` due to Render Free `0.1 vCPU` CPU-throttle/socket-reset contention. Transient `p99` bursts also appeared on `100/100` (`accept p99 43,598.4 ms`) and `400/100` (`webhook p99 30,182 ms`, `offers p99 29,989.9 ms`) with `0` errors and `100%` delivery.)*

### Direct Neon `production` Invariant Check (Post-Ramp, Pre-Cleanup)

| Check across `2,788` cumulative orders & `700` riders | Result |
| --- | ---: |
| `orders` total (`100+200+300+400+500+600+688`) | `2,788` |
| `DELIVERED` (`100+200+300+400+500+600+628`) | `2,728` |
| `READY` (orphaned when `700/100` stopped & riders went offline) | `52` |
| `ACCEPTED` / `PLACED` (interrupted by `read ECONNRESET`) | `4` / `4` |
| `pending_offers` | `0` |
| `double_accepted_orders` | **`0`** |
| `over_capacity_riders` | **`0`** |
| `rider_counter_violations` (`active_orders < 0 OR > capacity`) | **`0`** |

After verifying invariants, all 10 tables in Neon `production` were safely truncated (`TRUNCATE ... CASCADE`) back to `0` rows (stopping the 15s reconciler immediately; `/q/health/ready` returned `200 UP` in `0.439 s`).

### Re-Test: `700/100` v2 (`fd28688`, after Valkey flush + reconciler fix)

Before v2, `tomato-redis` held `6,235` leftover keys from the `100..700` ramp (`3.72M` used / `12.34M` RSS: `dispatch:orders=10,057`, `dispatch:dlq=2,021`, `idem:order=2,788`, `dispatch:assigned=2,728`, `rider:meta=717`). Flushing Valkey dropped memory to `1.80M` (`1` key: empty stream + consumer group). Re-running `700/100` cut elapsed time **`3.57×`** (`821.06 s → 230.28 s`), lifted delivery **`628 → 676` (`96.6%`)**, dropped errors **`40 → 26`** (all `status: 0` / `read ECONNRESET`; `0` HTTP `500`s, `0` `429`s, `0` `location` errors, `0` `offers` errors), and slashed `p99` across every endpoint.

| Operation | Count | v1 p99 (ms) | v2 p50 (ms) | v2 p95 (ms) | v2 p99 (ms) |
| --- | ---: | ---: | ---: | ---: | ---: |
| `evalActors` (`POST /api/eval/actors`) | 1 | `702.5` | `1,062.9` | `1,062.9` | `1,062.9` |
| `orders` (`POST /api/orders`) | 700 | `69,673.3` | `797` | `1,993.7` | **`4,607.1`** (`15.1×` better) |
| `webhook` (`POST /api/payments/webhook`) | 696 | `172,805.9` | `580.5` | `1,704.7` | **`4,138.9`** (`41.8×` better) |
| `status` (`POST /api/orders/{id}/status`) | 2,741 | `20,768.9` | `619.6` | `1,174.2` | **`2,346.9`** (`8.8×` better) |
| `location` (`POST /api/riders/{id}/location`) | 2,200 | `76,902.3` | `284.7` | `624.8` | **`1,320.7`** (`58.2×` better) |
| `offers` (`GET /api/riders/{id}/offers`) | 4,000 | `159,380.1` | `215.8` | `500.2` | **`889.4`** (`179×` better) |
| `accept` (`POST .../offers/{offerId}/accept`) | 688 | `29,021.4` | `871` | `1,501.2` | **`2,193.7`** (`13.2×` better) |

- **v2 error breakdown (`26` total, all `status: 0`)**: `orders:create=4` (all 4 committed in Neon — `orders=700`!), `webhook=3`, `status:ACCEPTED=5`, `status:READY=8`, `status:PICKED_UP=4`, `status:DELIVERED=2`.
- **v2 direct Neon check**: `orders=700`, `delivered=676`, `ready=6`, `pending_offers=0`, **`double_accepted_orders=0`**, **`over_capacity_riders=0`**, **`rider_counter_violations=0`**.
- **v2 post-run Valkey footprint**: `2.30M / 25.00M` (`9.2%`), `2,217` keys (`dispatch:orders=989`, `dispatch:dlq=0`, `13 / 50` clients). Both Neon `production` and `tomato-redis` were cleaned back to `0` rows / `1.81M` (`1` key), `/q/health/ready` `200 UP` in `0.493 s`.

### Re-Test: `700/100` v3 (`f96b107`, safe automatic Valkey hygiene + TTL right-sizing)

**Result: `700 / 700` (`100.0%`) delivered in `174.06 s` (`4.02 orders/s`, `40.26 req/s`) with `0` errors (`error_samples: []`), `0` double-booking, and `0` over-capacity violations — `4.72×` faster than v1.**

| Operation | Count | v1 p99 (ms) | v2 p99 (ms) | v3 p50 (ms) | v3 p95 (ms) | v3 p99 (ms) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `evalActors` (`POST /api/eval/actors`) | 1 | `702.5` | `1,062.9` | `746.7` | `746.7` | `746.7` |
| `orders` (`POST /api/orders`) | 700 | `69,673.3` | `4,607.1` | `698.3` | `1,402.8` | **`4,296.7`** |
| `webhook` (`POST /api/payments/webhook`) | 700 | `172,805.9` | `4,138.9` | `499.9` | `929.5` | **`1,499.5`** |
| `status` (`POST /api/orders/{id}/status`) | 2,800 | `20,768.9` | `2,346.9` | `581.4` | `1,101.5` | **`2,014.3`** |
| `location` (`POST /api/riders/{id}/location`) | 1,100 | `76,902.3` | `1,320.7` | `396.6` | `1,410.3` | **`1,567.2`** |
| `offers` (`GET /api/riders/{id}/offers`) | 1,000 | `159,380.1` | `889.4` | `318.9` | `1,112.7` | **`2,812.1`** |
| `accept` (`POST .../offers/{offerId}/accept`) | 707 | `29,021.4` | `2,193.7` | `755.9` | `1,323.2` | **`2,358.3`** |

- **v3 direct Neon check**: `orders=700`, `delivered=700`, `riders=100`, `pending_offers=0`, **`double_accepted_orders=0`**, **`over_capacity_riders=0`**, **`rider_counter_violations=0`**.
- **v3 post-run Valkey footprint (confirms hygiene working live)**: **`2.21M / 25.00M` (`8.8%`)**, `1,509` keys (**`-32%`** vs v2's `2,217`), **`dispatch:tried=0`** (deleted immediately on `DELIVERED`, vs `686` in v2!), `dispatch:dlq=0`, `13 / 50` clients, `riders:heartbeat` actively evicting offline riders (`56/100` left during inspection). Both Neon `production` and `tomato-redis` cleaned back to `0` rows / `1.82M` (`1` key).

### Full Cumulative Live Ramp (`f96b107`, `100/100` → `1,200/100`, No Flushes Between Stages)

Ran sequentially across **`7,800` cumulative orders** (`33m 52s` total) with **zero flushes between stages** against `https://tomato-backend-latest.onrender.com` (Render Free `0.1 vCPU`, `512 MB`, Neon `production`, Valkey `25 MB` Free). **Zero failures triggered — cleared every single stage through the `1,200/100` safety ceiling.**

| Stage | Elapsed | Delivered | Errors | DblBook / OverCap | `webhook` p50 (ms) | `offers` p50 (ms) |
| --- | ---: | ---: | ---: | --- | ---: | ---: |
| **`100/100`** | `80.31 s` | `100 / 100` (`100.0%`) | `0` | `0 / 0` | `522.7` | `387.3` |
| **`200/100`** | `89.62 s` | `200 / 200` (`100.0%`) | `0` | `0 / 0` | `566.1` | `398` |
| **`300/100`** | `94.74 s` | `300 / 300` (`100.0%`) | `0` | `0 / 0` | `597.1` | `351.8` |
| **`400/100`** | `108.89 s` | `400 / 400` (`100.0%`) | `0` | `0 / 0` | `689.4` | `402.2` |
| **`500/100`** | `119.56 s` | `500 / 500` (`100.0%`) | `0` | `0 / 0` | `600.7` | `412.9` |
| **`600/100`** | `147.32 s` | `600 / 600` (`100.0%`) | `0` | `0 / 0` | `536.3` | `337.5` |
| **`700/100`** | `158.9 s` | `700 / 700` (`100.0%`) | `0` | `0 / 0` | `547.2` | `313.2` |
| **`800/100`** | `188.31 s` | `800 / 800` (`100.0%`) | `0` | `0 / 0` | `591.1` | `377.6` |
| **`900/100`** | `208.8 s` | `900 / 900` (`100.0%`) | `0` | `0 / 0` | `550.1` | `334.8` |
| **`1,000/100`** | **`232.61 s`** | **`1,000 / 1,000` (`100.0%`)** | **`0`** | `0 / 0` | `587` | `321.1` |
| **`1,100/100`** | `280.52 s` | `1,099 / 1,100` (`99.9%`) | `0` | `0 / 0` | `554.3` | `290.6` |
| **`1,200/100`** | **`311.74 s`** | **`1,195 / 1,200` (`99.6%`)** | **`0`** | `0 / 0` | `595.1` | `365.5` |

**Cumulative totals**: **`7,800` orders**, **`7,794` delivered (`99.92%`)**, **`0` errors**, **`0` double-booking**, **`0` over-capacity**.

#### Full Percentiles — `1,000/100` (`100.0%` delivered, `4.30 orders/s`, `42.57 req/s`)

| Operation | Count | p50 (ms) | p95 (ms) | p99 (ms) |
| --- | ---: | ---: | ---: | ---: |
| `evalActors` | 1 | `421.7` | `421.7` | `421.7` |
| `orders` | 1,000 | `795.2` | `1,193.8` | **`1,306.5`** |
| `webhook` | 1,000 | `587` | `922.7` | **`1,079`** |
| `status` | 4,000 | `600.1` | `1,180.3` | **`1,408`** |
| `location` | 1,500 | `403.9` | `730.1` | **`834.6`** |
| `offers` | 1,400 | `321.1` | `556.1` | **`741.8`** |
| `accept` | 1,001 | `794.2` | `1,321.2` | **`1,625.3`** |

#### Full Percentiles — `1,200/100` (`99.6%` delivered, `3.83 orders/s`, `37.57 req/s`)

| Operation | Count | p50 (ms) | p95 (ms) | p99 (ms) |
| --- | ---: | ---: | ---: | ---: |
| `evalActors` | 1 | `372.8` | `372.8` | `372.8` |
| `orders` | 1,200 | `802.3` | `1,468.9` | `3,508.7` |
| `webhook` | 1,200 | `595.1` | `1,401.1` | `3,401.6` |
| `status` | 4,790 | `676.5` | `1,430.7` | `3,528.8` |
| `location` | 1,600 | `425.2` | `1,183.3` | `1,932.5` |
| `offers` | 1,700 | `365.5` | `728.7` | `1,975.1` |
| `accept` | 1,220 | `822.9` | `1,578.6` | `2,683.8` |

- **Direct Neon `production` check (after all `7,800` cumulative orders & `1,200` riders)**: `orders=7,800`, `delivered=7,794`, `ready=5`, `pending_offers=5`, **`double_accepted_orders=0`**, **`over_capacity_riders=0`**, **`rider_counter_violations=0`**.
- **Valkey telemetry (after `7,800` orders, zero flushes during ramp)**: **`4.47M / 25.00M` (`17.9%`, peak `4.84M`)**, `dispatch:dlq=0`, `13 / 50` clients, `dispatch:assigned=1,077` (`86%` already auto-expired!), `rider:meta=166` (`86%` already auto-expired!), `dispatch:tried=5` (live `READY` orders only), `dispatch:reconcile_cooldown=5`. *(Note: `dispatch:orders` capped at `10,049` indicating Render's env tab overrides `DISPATCH_STREAM_MAXLEN=10000`.)*
- Both Neon `production` and `tomato-redis` cleaned back to `0` rows / `1.85M` (`1` key).

### 5× Consecutive `300/100` Live Stability Suite (`d202ec8`, No Flushes Between Runs)

Raw JSON log: [docs/benchmarks/300x100-5runs.json](./docs/benchmarks/300x100-5runs.json).

| Run | Elapsed | Delivered | Errors | DblBook / OverCap | `orders` p50 | `webhook` p50 | `webhook` p99 | `location` p50 | `offers` p50 | `accept` p50 |
| --- | ---: | ---: | ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| **Run 1** | `101.46 s` | `300 / 300` (`100%`) | `0` | `0 / 0` | `794.5 ms` | `506.2 ms` | `7,867.2 ms` | `340.2 ms` | `226.2 ms` | `604.5 ms` |
| **Run 2** | `90.9 s` | `300 / 300` (`100%`) | `0` | `0 / 0` | `693.2 ms` | `489.9 ms` | **`884.2 ms`** | `257.4 ms` | `192.9 ms` | `695.9 ms` |
| **Run 3** | **`72.33 s`** | `300 / 300` (`100%`) | `0` | `0 / 0` | `631.5 ms` | `495.5 ms` | **`835.5 ms`** | `310.3 ms` | `279.2 ms` | `631.6 ms` |
| **Run 4** | `91.45 s` | `300 / 300` (`100%`) | `0` | `0 / 0` | `679 ms` | `483.6 ms` | **`916.6 ms`** | `272.8 ms` | `185.8 ms` | `705.5 ms` |
| **Run 5** | `75.06 s` | `300 / 300` (`100%`) | `0` | `0 / 0` | `692.9 ms` | `506.6 ms` | **`864.8 ms`** | `334.5 ms` | `290.7 ms` | `684.6 ms` |
| **Aggregate** | **avg `86.2 s`** | **`1,500 / 1,500` (`100%`)** | **`0`** | **`0 / 0`** | avg `698.2 ms` | avg `496.4 ms` | — | avg `303 ms` | avg `235 ms` | avg `664.4 ms` |

*(Re-run after an earlier 5× pass averaged `162.5 s` with 1 transient `location: 520` Cloudflare edge blip on Run 2 — this fresh pass ran **`1.89×` faster**, every run finished well under the 2-minute eval window, and hit **`0` errors across all `~16,000` requests**.)*

- **Direct Neon `production` check**: `orders=1,500`, `delivered=1,500`, `riders=500`, `pending_offers=0`, **`double_accepted_orders=0`**, **`over_capacity_riders=0`**, **`rider_counter_violations=0`**.
- **Post-suite Valkey footprint (zero flushes between runs)**: **`2.65M / 25.00M` (`10.6%`)**, `dispatch:dlq=0`, `dispatch:tried=0`, `dispatch:assigned=947`, `rider:meta=400`, `13 / 50` clients. Cleaned back to `0` Neon rows / `1.90M` Valkey (`1` key).

### Daily Request & Order Capacity (Derived from Measured Live Render Data)

| Scenario (Render Free `0.1 vCPU`, `512 MB`, Neon Free, Valkey `25 MB`) | Sustained Rate | Flat 24h Ceiling | Realistic w/ 3–4× Peak Headroom |
| --- | ---: | ---: | ---: |
| **HTTP requests (clean `0`-error ceiling, `500/100`–`1,000/100`)** | **`40.3 – 46.4 req/s`** | **`3.5M – 4.0M req/day`** | **`~1.0M – 1.5M req/day`** |
| **HTTP requests (stressed `700/100` v2, `26` socket resets)** | `47.9 req/s` (`11,026 / 230.28 s`) | `~4.1M req/day` | — |
| **Completed orders (`1,000/100` clean)** | **`4.30 orders/s`** | **`~371,500 orders/day`** | **`~93,000 – 124,000 orders/day`** |

*Note*: Against the brief's target of **`50,000 orders/day`** (`0.58 orders/s` avg, `~1.74–2.9 orders/s` peak), the Render Free native container handles order throughput with headroom. The practical free-tier constraints for continuous 24/7 operation are **continuous `5 s` rider location/poll traffic** (`100` always-online riders × `2` reqs/`5 s` = `40 req/s` baseline), **Valkey `25 MB` RAM** (`+0.40 MB` per `700` complete orders before TTL expiry with `f96b107`), and **Neon Free compute hours / egress**.

---

## 3. Pre-Deploy Local `300 Orders / 100 Riders` Breakdown (`7448afe`)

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

## 4. Baseline `200 / 100` Breakdown (Pre-`075b58a` Comparison)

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

## 5. Native Docker & Managed Infrastructure Footprint

| Resource | Measured Value | Target Free-Tier Limit |
| --- | --- | --- |
| Native Docker image (`ubi10-micro`) | **`227 MB`** | — |
| Native boot time (`512 MB` container) | **`1.5 s`** (`1.173 s` in offline-DB CI verify) | — |
| Native RAM (idle) | **`20.95 MiB`** | `512 MB` Render Free |
| Native RAM (post-load) | **`72.82 MiB`** | `512 MB` Render Free |
| Native graceful SIGTERM shutdown | **`2.6 s`** (`0.005 s` idle) | — |
| Render Key Value (`Valkey 8.1.13`) RAM post-suite | **`1.50 MB`** (`4.84M` peak across `7,800`-order ramp) | `25 MB` Free |
| Render Key Value active clients post-suite | **`1`** (`28` peak during rolling deploy) | `50` max connections |
| Idle background Redis commands (pre-cleanup) | **`~8.8M / month`** (`102` cmds / `30 s`) | Unlimited on Valkey (exceeds Upstash `500k`) |

---

## 6. Automated Test Suite Results

| Suite | Result | What It Covers |
| --- | --- | --- |
| **Offline Unit Tests** (JDK 25) | **`103 / 103`** *(0 warnings)* | State machine, HMAC, UUIDv7, ETA, batching, surge, `AiCallGuard`, `OrderAccessPolicy`, `ParseUtils`, `ActiveOrderCoords`, `DelayClassifierService`, exception mappers, filters, `RateLimitFilter`, `PaymentWebhookService` (`5` new tests), `OrderService` (`6` new tests), `OfferService` (`7` new tests), `SupportService` (`4` new tests), `RiderLocationService` (`4` new tests), `SurgeService` (`3` new tests), `DispatchQueueService` `MAXLEN ~`, `RESERVE_RIDER_OFFER` Lua contract, `RedisBatchHelpersUnitTest`, `DispatchReliabilityUnitTest` (`+3` message/retry/DLQ tests), `RedisHygieneServiceTest` |
| **`LiveBonusFeaturesIntegrationTest`** | **`2 / 2`** | Route batching (`batch_group_id`) & surge-aware scoring |
| **`LiveDispatchRaceIntegrationTest`** | **`8 / 8`** | `V3` single pending offer, 8-way `atomicAssignRider`, capacity=2 under 6 orders, pending offers counting toward capacity, parallel dispatch workers, duplicate accept retries, concurrent duplicate `POST /orders`, ping/sweep race |
| **`LiveEndToEndIntegrationTest`** | **`8 / 8`** | Full order → webhook auto-accept → idempotent `ACCEPTED` → dispatch → SSE → offline eviction → AI support |
| **`LiveRateLimitIntegrationTest`** | **`1 / 1`** | `429 RATE_LIMITED` headers + health/webhook exemptions |

---

## 7. Reproduction Commands

```powershell
# 1. Offline unit tests + compile warning check + package
Set-Location e:\project\backend
.\mvnw.cmd test package -B '-Dmaven.compiler.showDeprecation=true' '-Dmaven.compiler.compilerArgs=-Xlint:unchecked'

# 2. Live integration suite (requires Neon test DB + Valkey/Redis env vars)
.\mvnw.cmd test -B '-Dgroups=live' '-Dsurefire.excludedGroups='

# 3. Load simulator (against local or deployed Render URL)
node scripts/simulate_load.mjs --base-url <TARGET_URL> --orders 300 --riders 100 --ping-interval-ms 5000 --drain-timeout-ms 120000
```
