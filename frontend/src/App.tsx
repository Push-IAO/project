import { For, Show, createMemo, createSignal, onSettled } from 'solid-js'
import { API_BASE_URL, checkHealthReady } from './lib/api'
import { formatClock, shortId } from './lib/format'
import {
  SAMPLE_RESTAURANTS,
  SAMPLE_RIDERS_INITIAL,
  SAMPLE_SURGE_ZONES,
} from './lib/sampleData'
import {
  activeOrders,
  authDrawerOpen,
  evalActors,
  health,
  mode,
  navigate,
  navigateDoc,
  refreshHealth,
  route,
  selectedOrderId,
  session,
  setAuthDrawerOpen,
  setMode,
  setSelectedOrderId,
  setSelectedRiderId,
  type RouteKey,
} from './lib/store'
import type { SampleRiderPin } from './lib/types'
import { AuthDrawer } from './components/AuthDrawer'
import { CityMap } from './components/CityMap'
import { DownloadSection } from './components/DownloadSection'
import {
  BrandMark,
  IconArrowRight,
  IconClose,
  IconExternal,
  IconMenu,
} from './components/Icons'
import { OrderInspector } from './components/OrderInspector'
import { StatusPill } from './components/StatusPill'
import { DocsView } from './views/DocsView'
import { OpsView } from './views/OpsView'
import { OrdersView } from './views/OrdersView'
import { RiderView } from './views/RiderView'

const NAV_ITEMS: Array<{ key: RouteKey; label: string }> = [
  { key: 'dispatch', label: 'Dispatch' },
  { key: 'orders', label: 'Orders' },
  { key: 'rider', label: 'Rider' },
  { key: 'ops', label: 'Ops' },
  { key: 'docs', label: 'Docs' },
]

const WALKTHROUGH_STEPS = [
  {
    title: 'Spawn live actors',
    body: 'Provision riders, kitchens, and customers with real HS256 JWT tokens near Bangalore via POST /api/eval/actors.',
    actionLabel: 'Open Sandbox',
    action: () => setAuthDrawerOpen(true),
  },
  {
    title: 'Place an idempotent order',
    body: 'Submit items with an explicit Idempotency-Key. Click Replay Same Key to confirm the backend returns the exact same order without duplicating rows.',
    actionLabel: 'Open Orders',
    action: () => navigate('orders'),
  },
  {
    title: 'Pay via signed webhook',
    body: 'Sign payment.succeeded externally using the copy-ready curl snippet (zero secret in browser JS). Verified payment auto-accepts PLACED to ACCEPTED.',
    actionLabel: 'View Snippet',
    action: () => navigate('orders'),
  },
  {
    title: 'Mark ready to dispatch',
    body: 'Transitioning to READY enqueues the order onto Redis Stream dispatch:orders (MAXLEN ~ 10000). A bounded virtual-thread worker offers the nearest rider.',
    actionLabel: 'Inspect Order',
    action: () => navigate('dispatch'),
  },
  {
    title: 'Stream 5s rider pings & accept',
    body: 'Nudge or auto-ping a rider into Valkey GEO via 1-RTT Lua, watch the 30-second offer countdown tick, and accept atomically within capacity.',
    actionLabel: 'Open Rider',
    action: () => navigate('rider'),
  },
  {
    title: 'Watch SSE & ask AI support',
    body: 'Follow real-time coordinates and dynamic ETA over EventSource (?token=), or ask where/why delayed through tool-grounded Gemini with AiCallGuard fallback.',
    actionLabel: 'Read Architecture',
    action: () => navigateDoc('architecture'),
  },
]

const API_CONTRACT_ROWS: Array<{
  method: string
  path: string
  auth: string
  purpose: string
}> = [
  { method: 'POST', path: '/api/auth/register · /login', auth: 'Public', purpose: 'Register actor or mint HS256 JWT' },
  { method: 'POST', path: '/api/orders', auth: 'CUSTOMER / ADMIN', purpose: 'Idempotent order creation (Idempotency-Key)' },
  { method: 'GET', path: '/api/orders/{id}', auth: 'Owner / Rider / ADMIN', purpose: 'Order state, total, live point, dynamic ETA' },
  { method: 'POST', path: '/api/orders/{id}/status', auth: 'Role-gated', purpose: 'Legal transitions & cancellation rules' },
  { method: 'GET', path: '/api/orders/{id}/track', auth: 'Bearer or ?token=', purpose: 'Unbuffered SSE stream (snapshot, status, location)' },
  { method: 'POST', path: '/api/riders/{id}/location', auth: 'RIDER (self) / ADMIN', purpose: '1-RTT Lua GEO ping (60s silence → offline)' },
  { method: 'GET', path: '/api/riders/{id}/offers', auth: 'RIDER (self) / ADMIN', purpose: 'Zero-DB Redis fast-path pending offers' },
  { method: 'POST', path: '/api/riders/{id}/offers/{offerId}/accept', auth: 'RIDER (self) / ADMIN', purpose: 'Orders-first lock atomic accept' },
  { method: 'POST', path: '/api/riders/{id}/offers/{offerId}/decline', auth: 'RIDER (self) / ADMIN', purpose: 'Decline & re-enqueue order immediately' },
  { method: 'POST', path: '/api/payments/webhook', auth: 'HMAC X-Signature', purpose: 'Single-tx audit + auto-accept PLACED → ACCEPTED' },
  { method: 'POST', path: '/api/support/ask', auth: 'Participant / ADMIN', purpose: 'Tool-grounded Gemini + AiCallGuard fallback' },
  { method: 'GET', path: '/api/ops/surge · /api/support/delays', auth: 'ADMIN', purpose: 'Live geo-cell surge & delay classifications' },
  { method: 'POST', path: '/api/eval/actors', auth: 'EVAL_MODE_ENABLED', purpose: 'Automated test actor provisioning hook' },
]

export function App() {
  const [mobileMenuOpen, setMobileMenuOpen] = createSignal(false)
  const [sampleRiders, setSampleRiders] = createSignal<SampleRiderPin[]>(SAMPLE_RIDERS_INITIAL)
  const [lastUpdated, setLastUpdated] = createSignal(formatClock(new Date().toISOString()))
  const [readyNote, setReadyNote] = createSignal<string | null>(null)
  const [readyBusy, setReadyBusy] = createSignal(false)

  onSettled(() => {
    refreshHealth()
    const healthTimer = window.setInterval(refreshHealth, 60_000)

    const reduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches
    const animTimer = reduced
      ? null
      : window.setInterval(() => {
          if (mode() !== 'sample') return
          setSampleRiders((prev) =>
            prev.map((r) => {
              if (!r.online || !r.route || r.route.length < 2) return r
              const nextProgress = (r.progress + r.speed) % 1
              const segCount = r.route.length - 1
              const scaled = nextProgress * segCount
              const segIdx = Math.min(segCount - 1, Math.floor(scaled))
              const t = scaled - segIdx
              const [aLat, aLng] = r.route[segIdx]
              const [bLat, bLng] = r.route[segIdx + 1]
              return {
                ...r,
                progress: nextProgress,
                lat: aLat + (bLat - aLat) * t,
                lng: aLng + (bLng - aLng) * t,
              }
            }),
          )
          setLastUpdated(formatClock(new Date().toISOString()))
        }, 1200)

    return () => {
      window.clearInterval(healthTimer)
      if (animTimer != null) window.clearInterval(animTimer)
    }
  })

  const mapRiders = createMemo<SampleRiderPin[]>(() => {
    if (mode() === 'sample') return sampleRiders()
    const liveEa = evalActors()?.riders ?? []
    const orders = activeOrders()
    return liveEa.map((r, i) => {
      const matchedOrder = orders.find((o) => o.rider_id === r.id && o.rider_location)
      const angle = (i / Math.max(1, liveEa.length)) * Math.PI * 2
      return {
        id: r.id,
        label: `R${i + 1}`,
        lat: matchedOrder?.rider_location?.lat ?? 12.9716 + Math.sin(angle) * 0.008,
        lng: matchedOrder?.rider_location?.lng ?? 77.5946 + Math.cos(angle) * 0.008,
        heading: 0,
        activeOrders: orders.filter(
          (o) => o.rider_id === r.id && o.status !== 'DELIVERED' && o.status !== 'CANCELLED',
        ).length,
        capacity: r.capacity,
        online: matchedOrder?.rider_location?.online ?? true,
        progress: 0,
        speed: 0,
      }
    })
  })

  const mapRestaurants = createMemo(() => {
    if (mode() === 'sample') return SAMPLE_RESTAURANTS
    const liveEa = evalActors()?.restaurants ?? []
    return liveEa.map((r, i) => ({
      id: r.id,
      name: `K${i + 1} (${shortId(r.id, 4)})`,
      lat: 12.9716 + (i % 2 === 0 ? 1 : -1) * 0.004 * (i + 1),
      lng: 77.5946 + (i % 2 === 0 ? -1 : 1) * 0.005,
    }))
  })

  const selectedOrder = createMemo(() => {
    const list = activeOrders()
    return list.find((o) => o.id === selectedOrderId()) ?? list[0] ?? null
  })

  async function probeReadiness() {
    setReadyBusy(true)
    try {
      const res = await checkHealthReady()
      const checks = (res.data.checks ?? [])
        .map(
          (c) =>
            `${c.name.replace(' connection health check', '').replace(' connections health check', '')}: ${c.status}`,
        )
        .join(' · ')
      setReadyNote(`Ready (${res.elapsedMs} ms) — ${checks || res.data.status}`)
    } catch {
      setReadyNote('Readiness probe failed. Render or Neon may be waking up.')
    } finally {
      setReadyBusy(false)
    }
  }

  return (
    <div class="flex min-h-[100svh] flex-col bg-parchment text-espresso">
      {/* Dark Basalt Navigation Bar */}
      <header class="sticky top-0 z-30 border-b border-white/10 bg-basalt/95 backdrop-blur-md">
        <div class="mx-auto flex h-16 max-w-7xl items-center justify-between gap-4 px-4 sm:px-6 lg:px-8">
          <div class="flex items-center gap-6">
            <a
              href="#/"
              onClick={(e) => {
                e.preventDefault()
                navigate('dispatch')
                setMobileMenuOpen(false)
              }}
              class="inline-flex items-center gap-2.5 text-lg font-semibold tracking-tight text-ivory"
            >
              <BrandMark class="h-7 w-7 text-vermilion" />
              <span>Tomato</span>
            </a>

            <nav class="hidden items-center gap-1 md:flex" aria-label="Primary navigation">
              <For each={NAV_ITEMS}>
                {(item) => {
                  const active = () => route() === item.key
                  return (
                    <button
                      type="button"
                      onClick={() => navigate(item.key)}
                      class={`rounded-lg px-3.5 py-2 text-[15px] transition cursor-pointer ${
                        active()
                          ? 'bg-white/12 font-semibold text-ivory'
                          : 'font-normal text-ivory/70 hover:bg-white/8 hover:text-ivory'
                      }`}
                    >
                      {item.label}
                    </button>
                  )
                }}
              </For>
            </nav>
          </div>

          <div class="flex items-center gap-2.5">
            <button
              type="button"
              onClick={refreshHealth}
              class="hidden sm:inline-flex cursor-pointer"
              title="Refresh live backend health"
            >
              <StatusPill
                tone={health().status === 'up' ? 'dark-sage' : health().status === 'down' ? 'dark-tomato' : 'dark-saffron'}
                dot
              >
                <span class="tabular-nums">
                  {health().status === 'up'
                    ? `API Up${health().latencyMs != null ? ` · ${health().latencyMs}ms` : ''}`
                    : health().status === 'down'
                      ? 'API Unreachable'
                      : 'Checking API'}
                </span>
              </StatusPill>
            </button>

            <button
              type="button"
              onClick={() => setAuthDrawerOpen(true)}
              class="hidden rounded-lg border border-white/20 bg-white/8 px-3.5 py-2 text-sm font-medium text-ivory hover:bg-white/15 sm:inline-flex cursor-pointer"
            >
              {session()
                ? session()!.displayName.split(' ')[0]
                : evalActors()
                  ? 'Sandbox Active'
                  : 'Connect API'}
            </button>

            <button
              type="button"
              onClick={() => setMobileMenuOpen((v) => !v)}
              class="inline-flex h-10 w-10 items-center justify-center rounded-lg border border-white/15 bg-white/8 text-ivory md:hidden cursor-pointer"
              aria-label={mobileMenuOpen() ? 'Close menu' : 'Open menu'}
              aria-expanded={mobileMenuOpen() ? 'true' : 'false'}
            >
              {mobileMenuOpen() ? <IconClose /> : <IconMenu />}
            </button>
          </div>
        </div>

        {/* Mobile menu drawer */}
        <Show when={mobileMenuOpen()}>
          <div class="border-t border-white/10 bg-basalt-soft px-4 py-3 md:hidden">
            <div class="flex flex-col gap-1">
              <For each={NAV_ITEMS}>
                {(item) => (
                  <button
                    type="button"
                    onClick={() => {
                      navigate(item.key)
                      setMobileMenuOpen(false)
                    }}
                    class={`rounded-lg px-3 py-2.5 text-left text-sm cursor-pointer ${
                      route() === item.key
                        ? 'bg-white/12 font-semibold text-ivory'
                        : 'text-ivory/75 hover:bg-white/8'
                    }`}
                  >
                    {item.label}
                  </button>
                )}
              </For>
              <div class="mt-2 flex flex-wrap items-center gap-2 border-t border-white/10 pt-3">
                <StatusPill
                  tone={health().status === 'up' ? 'dark-sage' : 'dark-saffron'}
                  dot
                >
                  {health().status === 'up' ? 'API Up' : 'Checking API'}
                </StatusPill>
                <button
                  type="button"
                  onClick={() => {
                    setMobileMenuOpen(false)
                    setAuthDrawerOpen(true)
                  }}
                  class="rounded-lg border border-white/20 bg-white/10 px-3 py-1.5 text-xs font-medium text-ivory cursor-pointer"
                >
                  {session() || evalActors() ? 'Manage Session' : 'Connect API'}
                </button>
              </div>
            </div>
          </div>
        </Show>
      </header>

      <main class="flex-1">
        <Show when={route() === 'dispatch'}>
          {/* BAND 1 — Dramatic Dark Basalt Hero + Nocturnal Map + Live Inspector */}
          <section class="bg-basalt pb-12 pt-8 text-ivory sm:pb-16 sm:pt-12">
            <div class="mx-auto max-w-7xl px-4 sm:px-6 lg:px-8">
              <div class="mb-8 flex flex-col gap-6 lg:mb-10 lg:flex-row lg:items-end lg:justify-between">
                <div class="max-w-3xl">
                  <h1 class="text-4xl font-medium tracking-[-0.03em] text-ivory sm:text-5xl lg:text-[3.65rem] lg:leading-[1.04]">
                    50,000 orders a day.
                    <br />
                    <span class="text-gold">Zero double bookings.</span>
                  </h1>
                  <p class="mt-4 max-w-2xl text-[15px] leading-relaxed text-ivory/72 sm:text-base">
                    A live food-delivery dispatch console powered by a single Quarkus 4 native binary on Render, Valkey GEO + Lua atomic reservations, Neon PostgreSQL, unbuffered SSE tracking, and tool-grounded Gemini support.
                  </p>
                </div>

                <div class="flex flex-wrap items-center gap-3">
                  <button
                    type="button"
                    class="ts-button"
                    onClick={() => setAuthDrawerOpen(true)}
                  >
                    {evalActors() ? 'Manage Sandbox' : 'Spawn Eval Sandbox'}
                  </button>
                  <button
                    type="button"
                    onClick={() => navigateDoc('architecture')}
                    class="inline-flex min-h-[2.75rem] items-center justify-center gap-2 rounded-[0.65rem] border border-white/22 bg-white/8 px-4 py-2 text-sm font-medium text-ivory hover:bg-white/15 cursor-pointer"
                  >
                    Read Full Docs <IconArrowRight class="h-4 w-4" />
                  </button>
                  <a
                    href="#download"
                    class="inline-flex min-h-[2.75rem] items-center justify-center rounded-[0.65rem] border border-mint/35 bg-mint/12 px-4 py-2 text-sm font-medium text-mint hover:bg-mint/22"
                  >
                    Get Mobile App
                  </a>
                  <Show when={evalActors() || session()}>
                    <button
                      type="button"
                      onClick={() => setMode(mode() === 'live' ? 'sample' : 'live')}
                      class="inline-flex min-h-[2.75rem] items-center justify-center rounded-[0.65rem] border border-gold/40 bg-gold/15 px-3.5 py-2 text-xs font-semibold text-gold hover:bg-gold/25 cursor-pointer"
                    >
                      {mode() === 'live' ? 'View Sample' : 'View Live'}
                    </button>
                  </Show>
                </div>
              </div>

              {/* Linked Nocturnal City Map + Order Inspector */}
              <div class="grid grid-cols-1 gap-5 lg:grid-cols-[minmax(0,1.62fr)_minmax(0,1fr)]">
                <CityMap
                  source={mode()}
                  riders={mapRiders()}
                  restaurants={mapRestaurants()}
                  orders={activeOrders()}
                  surgeZones={mode() === 'sample' ? SAMPLE_SURGE_ZONES : []}
                  selectedOrderId={selectedOrderId()}
                  lastUpdated={lastUpdated()}
                  onSelectOrder={setSelectedOrderId}
                  onSelectRider={(rid) => {
                    setSelectedRiderId(rid)
                    const match = activeOrders().find((o) => o.rider_id === rid)
                    if (match) setSelectedOrderId(match.id)
                  }}
                />

                <OrderInspector
                  order={selectedOrder()}
                  onOpenAuth={() => setAuthDrawerOpen(true)}
                />
              </div>
            </div>
          </section>

          {/* BAND 2 — Sunlit Warm Ivory Interactive Walkthrough */}
          <section class="bg-ivory py-14 sm:py-20">
            <div class="mx-auto max-w-7xl px-4 sm:px-6 lg:px-8">
              <div class="flex flex-wrap items-end justify-between gap-4">
                <div class="max-w-2xl">
                  <h2 class="text-2xl font-medium tracking-[-0.02em] text-espresso sm:text-3xl">
                    Everything you can test right here
                  </h2>
                  <p class="mt-2 text-[15px] leading-relaxed text-mineral">
                    Follow the real order lifecycle from idempotent creation to signed payment, async dispatch, 5-second rider pings, and live tracking.
                  </p>
                </div>
                <button
                  type="button"
                  onClick={() => navigate('docs')}
                  class="inline-flex items-center gap-1.5 rounded-lg border border-line-strong bg-linen px-4 py-2 text-sm font-medium text-espresso hover:bg-sand cursor-pointer"
                >
                  Open All 9 Docs <IconArrowRight class="h-4 w-4" />
                </button>
              </div>

              <div class="mt-10 grid grid-cols-1 gap-x-8 gap-y-8 border-t border-line pt-8 md:grid-cols-2 lg:grid-cols-3">
                <For each={WALKTHROUGH_STEPS}>
                  {(step) => (
                    <div class="flex flex-col justify-between gap-4 border-b border-line pb-6 lg:border-b-0 lg:pb-0">
                      <div>
                        <h3 class="text-base font-semibold text-espresso">{step.title}</h3>
                        <p class="mt-2 text-sm leading-relaxed text-mineral">{step.body}</p>
                      </div>
                      <button
                        type="button"
                        onClick={step.action}
                        class="inline-flex w-fit items-center gap-1.5 text-sm font-semibold text-tomato hover:text-espresso cursor-pointer"
                      >
                        {step.actionLabel} <IconArrowRight class="h-3.5 w-3.5" />
                      </button>
                    </div>
                  )}
                </For>
              </div>
            </div>
          </section>

          {/* BAND 3 — Deep Cardamom Forest Proof & Engineering Scale Band */}
          <section class="bg-forest py-14 text-ivory sm:py-20">
            <div class="mx-auto max-w-7xl px-4 sm:px-6 lg:px-8">
              <div class="flex flex-wrap items-end justify-between gap-4">
                <div class="max-w-2xl">
                  <h2 class="text-2xl font-medium tracking-[-0.02em] text-ivory sm:text-3xl">
                    Built for free-tier limits, verified under load
                  </h2>
                  <p class="mt-2 text-sm leading-relaxed text-ivory/75 sm:text-[15px]">
                    Exact numbers from our 300-order / 100-rider load run, 19/19 live Neon + Valkey suite, and Mandrel 25 native 512 MB Docker build.
                  </p>
                </div>
                <div class="flex flex-wrap items-center gap-2.5">
                  <button
                    type="button"
                    disabled={readyBusy()}
                    onClick={probeReadiness}
                    class="rounded-lg border border-mint/35 bg-mint/15 px-4 py-2 text-xs font-semibold text-mint hover:bg-mint/25 disabled:opacity-50 cursor-pointer"
                  >
                    {readyBusy() ? 'Probing DB + Valkey…' : 'Probe Live DB & Valkey'}
                  </button>
                  <button
                    type="button"
                    onClick={() => navigateDoc('metrics')}
                    class="inline-flex items-center gap-1.5 rounded-lg border border-ivory/20 bg-ivory/8 px-4 py-2 text-xs font-medium text-ivory hover:bg-ivory/15 cursor-pointer"
                  >
                    View Metrics Doc <IconArrowRight class="h-3.5 w-3.5" />
                  </button>
                </div>
              </div>

              <Show when={readyNote()}>
                {(note) => (
                  <p class="mt-4 rounded-xl border border-mint/30 bg-forest-soft px-4 py-2.5 text-xs text-mint tabular-nums">
                    {note()}
                  </p>
                )}
              </Show>

              <dl class="mt-10 grid grid-cols-2 gap-x-8 gap-y-8 border-y border-ivory/15 py-9 sm:grid-cols-3 lg:grid-cols-5">
                <div>
                  <dt class="text-xs text-ivory/65">300/100 load errors</dt>
                  <dd class="mt-2 text-4xl font-semibold text-mint tabular-nums sm:text-5xl">0</dd>
                </div>
                <div>
                  <dt class="text-xs text-ivory/65">Double-booking races</dt>
                  <dd class="mt-2 text-4xl font-semibold text-ivory tabular-nums sm:text-5xl">0</dd>
                </div>
                <div>
                  <dt class="text-xs text-ivory/65">Over-capacity assigns</dt>
                  <dd class="mt-2 text-4xl font-semibold text-ivory tabular-nums sm:text-5xl">0</dd>
                </div>
                <div>
                  <dt class="text-xs text-ivory/65">Native container size</dt>
                  <dd class="mt-2 text-3xl font-semibold text-gold tabular-nums sm:text-4xl">227 MB</dd>
                </div>
                <div>
                  <dt class="text-xs text-ivory/65">Idle native RAM</dt>
                  <dd class="mt-2 text-3xl font-semibold text-gold tabular-nums sm:text-4xl">20.95 MiB</dd>
                </div>
              </dl>

              <div class="mt-8 grid grid-cols-1 gap-6 text-sm text-ivory/80 md:grid-cols-3">
                <div>
                  <h3 class="font-semibold text-ivory">Atomic 1-RTT Lua + V3 index</h3>
                  <p class="mt-1.5 text-xs leading-relaxed text-ivory/70">
                    Pending offers count toward rider capacity inside <code class="text-gold">RESERVE_RIDER_OFFER</code>. Postgres enforces one live pending offer and one accepted rider per order.
                  </p>
                </div>
                <div>
                  <h3 class="font-semibold text-ivory">Virtual threads + zero-DB hot paths</h3>
                  <p class="mt-1.5 text-xs leading-relaxed text-ivory/70">
                    Bounded Java 25 virtual-thread dispatch workers plus 9 <code class="text-gold">@RunOnVirtualThread</code> routes. Rider pings take 1 Redis RTT and 0 Postgres queries.
                  </p>
                </div>
                <div>
                  <h3 class="font-semibold text-ivory">Guarded AI + bounded streams</h3>
                  <p class="mt-1.5 text-xs leading-relaxed text-ivory/70">
                    Zero-dependency <code class="text-gold">AiCallGuard</code> circuit breaker protects Gemini quota with deterministic fallbacks. Dispatch streams cap memory via <code class="text-gold">MAXLEN ~ 10000</code>.
                  </p>
                </div>
              </div>
            </div>
          </section>

          {/* BAND 4 — Mobile App Download & Self-Update Flow */}
          <DownloadSection />

          {/* BAND 5 — Warm Parchment API Contract Reference */}
          <section class="bg-parchment py-14 sm:py-20">
            <div class="mx-auto max-w-7xl px-4 sm:px-6 lg:px-8">
              <div class="flex flex-wrap items-end justify-between gap-4">
                <div>
                  <h2 class="text-2xl font-medium tracking-[-0.02em] text-espresso sm:text-3xl">
                    API Contract Overview
                  </h2>
                  <p class="mt-2 text-sm text-mineral">
                    One consistent <code class="rounded bg-sand px-1.5 py-0.5 text-xs text-espresso">ApiErrorResponse</code> format with <code class="rounded bg-sand px-1.5 py-0.5 text-xs text-espresso">request_id</code> correlation across every route.
                  </p>
                </div>
                <div class="flex flex-wrap gap-2">
                  <button
                    type="button"
                    onClick={() => navigateDoc('backend-api')}
                    class="rounded-lg border border-line-strong bg-linen px-4 py-2 text-xs font-medium text-espresso hover:bg-sand cursor-pointer"
                  >
                    Full API Docs
                  </button>
                  <a
                    href={`${API_BASE_URL}/docs/`}
                    target="_blank"
                    rel="noreferrer"
                    class="inline-flex items-center gap-1.5 rounded-lg bg-basalt px-4 py-2 text-xs font-medium text-ivory hover:bg-basalt-soft"
                  >
                    Live Swagger UI <IconExternal />
                  </a>
                </div>
              </div>

              <div class="surface-sheet mt-6 overflow-hidden">
                <div class="overflow-x-auto">
                  <table class="w-full min-w-[660px] text-left text-sm">
                    <thead class="border-b border-line bg-sand/70 text-xs text-mineral">
                      <tr>
                        <th class="px-5 py-3 font-medium">Method</th>
                        <th class="px-4 py-3 font-medium">Endpoint</th>
                        <th class="px-4 py-3 font-medium">Auth</th>
                        <th class="px-5 py-3 font-medium">Behavior</th>
                      </tr>
                    </thead>
                    <tbody class="divide-y divide-line">
                      <For each={API_CONTRACT_ROWS}>
                        {(row) => (
                          <tr class="hover:bg-sand/35">
                            <td class="px-5 py-3">
                              <span
                                class={`inline-block rounded px-2 py-0.5 text-[11px] font-semibold ${
                                  row.method === 'POST'
                                    ? 'bg-tomato-soft text-tomato'
                                    : 'bg-sage-soft text-sage'
                                }`}
                              >
                                {row.method}
                              </span>
                            </td>
                            <td class="px-4 py-3 text-xs font-medium text-espresso tabular-nums">
                              {row.path}
                            </td>
                            <td class="px-4 py-3 text-xs text-mineral whitespace-nowrap">
                              {row.auth}
                            </td>
                            <td class="px-5 py-3 text-xs text-mineral">{row.purpose}</td>
                          </tr>
                        )}
                      </For>
                    </tbody>
                  </table>
                </div>
              </div>
            </div>
          </section>
        </Show>

        <Show when={route() === 'orders'}>
          <div class="mx-auto max-w-7xl px-4 py-8 sm:px-6 lg:px-8">
            <OrdersView />
          </div>
        </Show>

        <Show when={route() === 'rider'}>
          <div class="mx-auto max-w-7xl px-4 py-8 sm:px-6 lg:px-8">
            <RiderView />
          </div>
        </Show>

        <Show when={route() === 'ops'}>
          <div class="mx-auto max-w-7xl px-4 py-8 sm:px-6 lg:px-8">
            <OpsView />
          </div>
        </Show>

        <Show when={route() === 'docs'}>
          <div class="mx-auto max-w-7xl px-4 py-8 sm:px-6 lg:px-8">
            <DocsView />
          </div>
        </Show>
      </main>

      {/* Deep Basalt Footer */}
      <footer class="border-t border-white/10 bg-basalt text-ivory/70">
        <div class="mx-auto flex max-w-7xl flex-wrap items-center justify-between gap-4 px-4 py-7 text-xs sm:px-6 lg:px-8">
          <div class="flex flex-wrap items-center gap-x-4 gap-y-1">
            <span class="inline-flex items-center gap-2 font-medium text-ivory">
              <BrandMark class="h-4 w-4 text-vermilion" /> Tomato Dispatch
            </span>
            <span>Quarkus 4 Native · SolidJS · Tailwind CSS v4</span>
            <span class="text-ivory/50 tabular-nums">{API_BASE_URL}</span>
          </div>
          <div class="flex flex-wrap items-center gap-x-5 gap-y-1">
            <button
              type="button"
              onClick={() => navigate('docs')}
              class="hover:text-ivory cursor-pointer"
            >
              Docs Library
            </button>
            <a
              href="#download"
              onClick={(e) => {
                if (route() !== 'dispatch') {
                  e.preventDefault()
                  navigate('dispatch')
                  window.setTimeout(() => {
                    document.getElementById('download')?.scrollIntoView({ behavior: 'smooth' })
                  }, 60)
                }
              }}
              class="hover:text-ivory"
            >
              Download App
            </a>
            <a href={`${API_BASE_URL}/docs/`} target="_blank" rel="noreferrer" class="hover:text-ivory">
              Swagger UI
            </a>
            <a href={`${API_BASE_URL}/q/openapi`} target="_blank" rel="noreferrer" class="hover:text-ivory">
              OpenAPI YAML
            </a>
            <a href="https://github.com/Push-IAO/project" target="_blank" rel="noreferrer" class="hover:text-ivory">
              GitHub
            </a>
            <a href="mailto:pushpakmjaiswal@gmail.com" class="hover:text-ivory">
              Security & Reports
            </a>
          </div>
        </div>
      </footer>

      <AuthDrawer open={authDrawerOpen()} onClose={() => setAuthDrawerOpen(false)} />
    </div>
  )
}

export default App
