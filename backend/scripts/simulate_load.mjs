#!/usr/bin/env node
/**
 * G2 Load Simulator for Tomato Dispatch API (zero dependencies, Node 20+).
 *
 * Defaults: 200 orders and 100 moving riders around Bengaluru (12.9716, 77.5946).
 *
 * Example:
 *   node backend/scripts/simulate_load.mjs
 *   node backend/scripts/simulate_load.mjs --base-url http://localhost:8080 --orders 200 --riders 100 --ping-interval-ms 5000
 */

import crypto from "node:crypto";
import { performance } from "node:perf_hooks";

function parseArgs(argv) {
  const opts = {
    baseUrl: process.env.BASE_URL || "http://localhost:8080",
    orders: 200,
    riders: 100,
    restaurants: 10,
    customers: 50,
    riderCapacity: 2,
    webhookSecret: process.env.PAYMENT_WEBHOOK_SECRET || "whsec_aiopen_r2_test",
    concurrency: 20,
    pingRounds: 3,
    pingIntervalMs: 1000,
    sseSample: 5,
    drainTimeoutMs: 15000,
    autoDeliver: true,
    centerLat: 12.9716,
    centerLng: 77.5946,
  };

  for (let i = 0; i < argv.length; i++) {
    const key = argv[i];
    const next = argv[i + 1];
    switch (key) {
      case "--base-url": opts.baseUrl = next.replace(/\/+$/, ""); i++; break;
      case "--orders": opts.orders = Number(next); i++; break;
      case "--riders": opts.riders = Number(next); i++; break;
      case "--restaurants": opts.restaurants = Number(next); i++; break;
      case "--customers": opts.customers = Number(next); i++; break;
      case "--rider-capacity": opts.riderCapacity = Number(next); i++; break;
      case "--webhook-secret": opts.webhookSecret = next; i++; break;
      case "--concurrency": opts.concurrency = Number(next); i++; break;
      case "--ping-rounds": opts.pingRounds = Number(next); i++; break;
      case "--ping-interval-ms": opts.pingIntervalMs = Number(next); i++; break;
      case "--sse-sample": opts.sseSample = Number(next); i++; break;
      case "--drain-timeout-ms": opts.drainTimeoutMs = Number(next); i++; break;
      case "--auto-deliver": opts.autoDeliver = next !== "false"; i++; break;
      default:
        if (key === "--help" || key === "-h") {
          console.log("Flags: --base-url --orders --riders --restaurants --customers --rider-capacity --webhook-secret --concurrency --ping-rounds --ping-interval-ms --sse-sample --drain-timeout-ms --auto-deliver");
          process.exit(0);
        }
        throw new Error(`Unknown argument: ${key}`);
    }
  }
  return opts;
}

const latencies = {
  evalActors: [],
  orders: [],
  webhook: [],
  status: [],
  location: [],
  offers: [],
  accept: [],
};

const stats = {
  ordersCreated: 0,
  ordersPaid: 0,
  ordersAcceptedByRest: 0,
  ordersReady: 0,
  riderPings: 0,
  offersSeen: 0,
  offersAccepted: 0,
  ordersPickedUp: 0,
  ordersDelivered: 0,
  sseEvents: 0,
  errors: 0,
};

const errorSamples = [];
const assignedOrderToRider = new Map();
const riderAcceptedCounts = new Map();
const orderToRestaurant = new Map();
let doubleBookingViolations = 0;

function recordError(label, detail) {
  stats.errors++;
  if (errorSamples.length < 15) {
    errorSamples.push(`${label}: ${detail}`);
  }
}

function signWebhook(secret, rawBody) {
  const t = Math.floor(Date.now() / 1000);
  const sig = crypto.createHmac("sha256", secret).update(`${t}.${rawBody}`).digest("hex");
  return `t=${t},v1=${sig}`;
}

async function httpJson(bucket, url, init = {}) {
  const start = performance.now();
  let res;
  try {
    res = await fetch(url, init);
  } catch (err) {
    const elapsed = performance.now() - start;
    if (bucket && latencies[bucket]) {
      latencies[bucket].push(elapsed);
    }
    return { status: 0, ok: false, json: null, text: err?.cause?.message || err.message || "fetch failed" };
  }
  const elapsed = performance.now() - start;
  if (bucket && latencies[bucket]) {
    latencies[bucket].push(elapsed);
  }
  const text = await res.text();
  let json = null;
  if (text) {
    try {
      json = JSON.parse(text);
    } catch {
      json = { raw: text };
    }
  }
  return { status: res.status, ok: res.ok, json, text };
}

async function mapWithConcurrency(items, limit, fn) {
  let index = 0;
  const workers = Array.from({ length: Math.min(limit, items.length) }, async () => {
    while (true) {
      const current = index++;
      if (current >= items.length) return;
      await fn(items[current], current);
    }
  });
  await Promise.all(workers);
}

function percentile(values, p) {
  if (!values.length) return 0;
  const sorted = [...values].sort((a, b) => a - b);
  const idx = Math.min(sorted.length - 1, Math.ceil((p / 100) * sorted.length) - 1);
  return Math.round(sorted[idx] * 10) / 10;
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

async function watchSse(url, token, signal) {
  try {
    const res = await fetch(url, {
      headers: { Authorization: `Bearer ${token}`, Accept: "text/event-stream" },
      signal,
    });
    if (!res.ok || !res.body) return;
    const reader = res.body.getReader();
    const decoder = new TextDecoder();
    let buffer = "";
    while (!signal.aborted) {
      const { value, done } = await reader.read();
      if (done) break;
      buffer += decoder.decode(value, { stream: true });
      const parts = buffer.split("\n\n");
      buffer = parts.pop() || "";
      for (const chunk of parts) {
        if (chunk.includes("data:")) {
          stats.sseEvents++;
        }
      }
    }
  } catch (err) {
    if (!signal.aborted) {
      recordError("sse", err.message);
    }
  }
}

async function main() {
  const opts = parseArgs(process.argv.slice(2));
  const simStart = performance.now();

  console.log(`Tomato Simulator -> ${opts.baseUrl} | orders=${opts.orders} riders=${opts.riders} restaurants=${opts.restaurants} customers=${opts.customers} capacity=${opts.riderCapacity}`);

  // 1) Provision actors via eval hook
  const evalRes = await httpJson("evalActors", `${opts.baseUrl}/api/eval/actors`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      riders: opts.riders,
      restaurants: opts.restaurants,
      customers: opts.customers,
      near: { lat: opts.centerLat, lng: opts.centerLng },
      rider_capacity: opts.riderCapacity,
    }),
  });
  if (!evalRes.ok) {
    throw new Error(`POST /api/eval/actors failed (${evalRes.status}): ${evalRes.text}`);
  }

  const riders = evalRes.json.riders.map((r, i) => {
    const angle = (2 * Math.PI * i) / Math.max(1, opts.riders);
    const radiusDeg = 0.004 + (i % 5) * 0.003;
    return {
      ...r,
      lat: opts.centerLat + Math.sin(angle) * radiusDeg,
      lng: opts.centerLng + Math.cos(angle) * radiusDeg,
      dLat: Math.cos(angle) * 0.0012,
      dLng: -Math.sin(angle) * 0.0012,
      activeOrders: new Set(),
    };
  });
  const restaurants = evalRes.json.restaurants;
  const customers = evalRes.json.customers;
  const riderById = new Map(riders.map((r) => [r.id, r]));

  // 2) Initial wave of moving rider pings so all 100 riders are online in Redis GEO before orders hit READY
  await mapWithConcurrency(riders, Math.min(opts.concurrency, 25), async (rider) => {
    const r = await httpJson("location", `${opts.baseUrl}/api/riders/${rider.id}/location`, {
      method: "POST",
      headers: { Authorization: `Bearer ${rider.token}`, "Content-Type": "application/json" },
      body: JSON.stringify({ lat: rider.lat, lng: rider.lng, speed_kmh: 25.0 }),
    });
    if (r.ok) stats.riderPings++;
    else recordError("location:init", `${r.status} ${r.text}`);
  });

  // 3) Start background moving rider loop (pings + polling /offers + accepting + delivering)
  const stopController = new AbortController();
  let ordersDone = false;
  let lastPingAt = Date.now();
  const riderLoopPromise = (async () => {
    for (let round = 0; (round < opts.pingRounds || !ordersDone) && !stopController.signal.aborted; round++) {
      lastPingAt = Date.now();
      await mapWithConcurrency(riders, Math.min(opts.concurrency, 25), async (rider) => {
        rider.lat += rider.dLat;
        rider.lng += rider.dLng;
        const ping = await httpJson("location", `${opts.baseUrl}/api/riders/${rider.id}/location`, {
          method: "POST",
          headers: { Authorization: `Bearer ${rider.token}`, "Content-Type": "application/json" },
          body: JSON.stringify({ lat: rider.lat, lng: rider.lng, speed_kmh: 26.5 }),
        });
        if (ping.ok) stats.riderPings++;
        else recordError("location", `${ping.status}`);

        if (!opts.autoDeliver) return;

        const offersRes = await httpJson("offers", `${opts.baseUrl}/api/riders/${rider.id}/offers`, {
          headers: { Authorization: `Bearer ${rider.token}` },
        });
        if (!offersRes.ok) return;
        const offers = offersRes.json?.offers || [];
        stats.offersSeen += offers.length;

        for (const offer of offers) {
          if (rider.activeOrders.size >= rider.capacity) break;
          const acc = await httpJson("accept", `${opts.baseUrl}/api/riders/${rider.id}/offers/${offer.offer_id}/accept`, {
            method: "POST",
            headers: { Authorization: `Bearer ${rider.token}` },
          });
          if (acc.ok) {
            stats.offersAccepted++;
            rider.activeOrders.add(offer.order_id);
            const prevOwner = assignedOrderToRider.get(offer.order_id);
            if (prevOwner && prevOwner !== rider.id) {
              doubleBookingViolations++;
            }
            assignedOrderToRider.set(offer.order_id, rider.id);
            riderAcceptedCounts.set(rider.id, (riderAcceptedCounts.get(rider.id) || 0) + 1);

            const pick = await httpJson("status", `${opts.baseUrl}/api/orders/${offer.order_id}/status`, {
              method: "POST",
              headers: { Authorization: `Bearer ${rider.token}`, "Content-Type": "application/json" },
              body: JSON.stringify({ status: "PICKED_UP" }),
            });
            if (pick.ok) {
              stats.ordersPickedUp++;
              const deliv = await httpJson("status", `${opts.baseUrl}/api/orders/${offer.order_id}/status`, {
                method: "POST",
                headers: { Authorization: `Bearer ${rider.token}`, "Content-Type": "application/json" },
                body: JSON.stringify({ status: "DELIVERED" }),
              });
              if (deliv.ok) {
                stats.ordersDelivered++;
                rider.activeOrders.delete(offer.order_id);
              } else {
                recordError("status:DELIVERED", `${deliv.status}`);
              }
            } else {
              recordError("status:PICKED_UP", `${pick.status}`);
            }
          }
        }
      });
      if ((round + 1 < opts.pingRounds || !ordersDone) && !stopController.signal.aborted) {
        await sleep(opts.pingIntervalMs);
      }
    }
  })();

  // 4) Drive orders: POST /orders -> HMAC webhook -> ACCEPTED -> READY
  const sseTasks = [];
  const orderIndexes = Array.from({ length: opts.orders }, (_, i) => i);
  await mapWithConcurrency(orderIndexes, opts.concurrency, async (i) => {
    const rest = restaurants[i % restaurants.length];
    const cust = customers[i % customers.length];
    const idemKey = `sim-${Date.now()}-${i}-${crypto.randomUUID()}`;
    const unitPrice = 10 + (i % 15);
    const totalExpected = Number((unitPrice * 2).toFixed(2));

    const createRes = await httpJson("orders", `${opts.baseUrl}/api/orders`, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${cust.token}`,
        "Idempotency-Key": idemKey,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({
        restaurant_id: rest.id,
        dropoff_lat: opts.centerLat + (((i % 10) - 5) * 0.004),
        dropoff_lng: opts.centerLng + (((Math.floor(i / 10) % 10) - 5) * 0.004),
        items: [{ name: `Combo #${i % 7}`, quantity: 2, unit_price: unitPrice }],
      }),
    });
    if (!createRes.ok) {
      recordError("orders:create", `${createRes.status} ${createRes.text}`);
      return;
    }
    stats.ordersCreated++;
    const orderId = createRes.json.id;
    orderToRestaurant.set(orderId, rest.id);

    if (i < opts.sseSample) {
      sseTasks.push(watchSse(`${opts.baseUrl}/api/orders/${orderId}/track`, cust.token, stopController.signal));
    }

    const webhookBody = JSON.stringify({
      id: `sim_evt_${orderId}`,
      type: "payment.succeeded",
      data: { order_id: orderId, amount: totalExpected },
    });
    const payRes = await httpJson("webhook", `${opts.baseUrl}/api/payments/webhook`, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "X-Signature": signWebhook(opts.webhookSecret, webhookBody),
      },
      body: webhookBody,
    });
    if (!payRes.ok) {
      recordError("webhook", `${payRes.status} ${payRes.text}`);
      return;
    }
    stats.ordersPaid++;

    const accRes = await httpJson("status", `${opts.baseUrl}/api/orders/${orderId}/status`, {
      method: "POST",
      headers: { Authorization: `Bearer ${rest.token}`, "Content-Type": "application/json" },
      body: JSON.stringify({ status: "ACCEPTED" }),
    });
    if (!accRes.ok) {
      recordError("status:ACCEPTED", `${accRes.status}`);
      return;
    }
    stats.ordersAcceptedByRest++;

    const readyRes = await httpJson("status", `${opts.baseUrl}/api/orders/${orderId}/status`, {
      method: "POST",
      headers: { Authorization: `Bearer ${rest.token}`, "Content-Type": "application/json" },
      body: JSON.stringify({ status: "READY" }),
    });
    if (!readyRes.ok) {
      recordError("status:READY", `${readyRes.status}`);
      return;
    }
    stats.ordersReady++;
  });

  ordersDone = true;
  await riderLoopPromise;

  // 5) Brief drain pass so riders accept & deliver orders dispatched near the end
  if (opts.autoDeliver && opts.drainTimeoutMs > 0) {
    const drainUntil = Date.now() + opts.drainTimeoutMs;
    while (stats.ordersDelivered < stats.ordersReady && Date.now() < drainUntil) {
      const shouldPing = Date.now() - lastPingAt >= opts.pingIntervalMs;
      if (shouldPing) {
        lastPingAt = Date.now();
      }
      await mapWithConcurrency(riders, Math.min(opts.concurrency, 25), async (rider) => {
        if (shouldPing) {
          rider.lat += rider.dLat;
          rider.lng += rider.dLng;
          const ping = await httpJson("location", `${opts.baseUrl}/api/riders/${rider.id}/location`, {
            method: "POST",
            headers: { Authorization: `Bearer ${rider.token}`, "Content-Type": "application/json" },
            body: JSON.stringify({ lat: rider.lat, lng: rider.lng, speed_kmh: 26.5 }),
          });
          if (ping.ok) stats.riderPings++;
        }
        const offersRes = await httpJson("offers", `${opts.baseUrl}/api/riders/${rider.id}/offers`, {
          headers: { Authorization: `Bearer ${rider.token}` },
        });
        if (!offersRes.ok) return;
        const drainOffers = offersRes.json?.offers || [];
        stats.offersSeen += drainOffers.length;
        for (const offer of drainOffers) {
          const acc = await httpJson("accept", `${opts.baseUrl}/api/riders/${rider.id}/offers/${offer.offer_id}/accept`, {
            method: "POST",
            headers: { Authorization: `Bearer ${rider.token}` },
          });
          if (!acc.ok) continue;
          stats.offersAccepted++;
          const prevOwner = assignedOrderToRider.get(offer.order_id);
          if (prevOwner && prevOwner !== rider.id) doubleBookingViolations++;
          assignedOrderToRider.set(offer.order_id, rider.id);

          const pick = await httpJson("status", `${opts.baseUrl}/api/orders/${offer.order_id}/status`, {
            method: "POST",
            headers: { Authorization: `Bearer ${rider.token}`, "Content-Type": "application/json" },
            body: JSON.stringify({ status: "PICKED_UP" }),
          });
          if (pick.ok) {
            stats.ordersPickedUp++;
            const deliv = await httpJson("status", `${opts.baseUrl}/api/orders/${offer.order_id}/status`, {
              method: "POST",
              headers: { Authorization: `Bearer ${rider.token}`, "Content-Type": "application/json" },
              body: JSON.stringify({ status: "DELIVERED" }),
            });
            if (deliv.ok) stats.ordersDelivered++;
          }
        }
      });
      if (stats.ordersDelivered < stats.ordersReady) {
        await sleep(500);
      }
    }
  }

  stopController.abort();
  await Promise.allSettled(sseTasks);

  let maxConcurrentCheckViolations = 0;
  for (const r of riders) {
    if (r.activeOrders.size > r.capacity) {
      maxConcurrentCheckViolations++;
    }
  }

  const totalSec = ((performance.now() - simStart) / 1000).toFixed(2);
  const report = {
    elapsed_seconds: Number(totalSec),
    stats,
    invariants: {
      double_booking_violations: doubleBookingViolations,
      over_capacity_violations: maxConcurrentCheckViolations,
      riders_tracked: riderById.size,
      unique_orders_assigned: assignedOrderToRider.size,
    },
    latency_ms: Object.fromEntries(
      Object.entries(latencies).map(([k, arr]) => [
        k,
        { count: arr.length, p50: percentile(arr, 50), p95: percentile(arr, 95), p99: percentile(arr, 99) },
      ])
    ),
    error_samples: errorSamples,
  };

  console.log("\n=== SIMULATION REPORT ===");
  console.log(JSON.stringify(report, null, 2));

  if (doubleBookingViolations > 0 || maxConcurrentCheckViolations > 0 || stats.ordersCreated === 0) {
    process.exit(1);
  }
}

main().catch((err) => {
  console.error("Simulator failed:", err);
  process.exit(1);
});
