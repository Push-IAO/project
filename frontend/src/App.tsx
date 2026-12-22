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
import { BrandMark, IconExternal, IconMenu, IconClose } from './components/Icons'
import { OrderInspector } from './components/OrderInspector'
import { StatusPill } from './components/StatusPill'
import { OpsView } from './views/OpsView'
import { OrdersView } from './views/OrdersView'
import { RiderView } from './views/RiderView'

const NAV_ITEMS: Array<{ key: RouteKey; label: string }> = [
  { key: 'dispatch', label: 'Dispatch' },
  { key: 'orders', label: 'Orders' },
  { key: 'rider', label: 'Rider' },
  { key: 'ops', label: 'Ops' },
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

    // Smoothly animate sample riders along their route segments (disabled when user prefers reduced motion).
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
        activeOrders: orders.filter((o) => o.rider_id === r.id && o.status !== 'DELIVERED' && o.status !== 'CANCELLED').length,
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
      lat: 12.9716 + ((i % 2 === 0 ? 1 : -1) * 0.004 * (i + 1)),
      lng: 77.5946 + ((i % 2 === 0 ? -1 : 1) * 0.005),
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
        .map((c) => `${c.name.replace(' connection health check', '').replace(' connections health check', '')}: ${c.status}`)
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
      {/* Top navigation bar */}
      <header class="sticky top-0 z-30 border-b border-line bg-parchment/92 backdrop-blur-md">
        <div class="mx-auto flex h-16 max-w-7xl items-center justify-between gap-4 px-4 sm:px-6 lg:px-8">
          <div class="flex items-center gap-6">
            <a
              href="#/"
              onClick={(e) => {
                e.preventDefault()
                navigate('dispatch')
                setMobileMenuOpen(false)
              }}
              class="inline-flex items-center gap-2.5 text-lg font-semibold tracking-tight text-espresso"
            >
              <BrandMark class="h-7 w-7 text-tomato" />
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
                          ? 'bg-sand font-semibold text-espresso'
                          : 'font-normal text-mineral hover:bg-sand/60 hover:text-espresso'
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
                tone={health().status === 'up' ? 'sage' : health().status === 'down' ? 'tomato' : 'saffron'}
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
              class="hidden rounded-lg border border-line-strong bg-linen px-3.5 py-2 text-sm font-medium text-espresso hover:bg-sand sm:inline-flex cursor-pointer"
            >
              {session() ? session()!.displayName.split(' ')[0] : evalActors() ? 'Sandbox Active' : 'Connect API'}
            </button>

            <button
              type="button"
              onClick={() => setMobileMenuOpen((v) => !v)}
              class="inline-flex h-10 w-10 items-center justify-center rounded-lg border border-line bg-linen text-espresso md:hidden cursor-pointer"
              aria-label={mobileMenuOpen() ? 'Close menu' : 'Open menu'}
              aria-expanded={mobileMenuOpen() ? 'true' : 'false'}
            >
              {mobileMenuOpen() ? <IconClose /> : <IconMenu />}
            </button>
          </div>
        </div>

        {/* Mobile navigation drawer */}
        <Show when={mobileMenuOpen()}>
          <div class="border-t border-line bg-linen px-4 py-3 md:hidden">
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
                        ? 'bg-sand font-semibold text-espresso'
                        : 'text-mineral hover:bg-sand/60'
                    }`}
                  >
                    {item.label}
                  </button>
                )}
              </For>
              <div class="mt-2 flex flex-wrap items-center gap-2 border-t border-line pt-3">
                <StatusPill tone={health().status === 'up' ? 'sage' : 'saffron'} dot>
                  {health().status === 'up' ? 'API Up' : 'Checking API'}
                </StatusPill>
                <button
                  type="button"
                  onClick={() => {
                    setMobileMenuOpen(false)
                    setAuthDrawerOpen(true)
                  }}
                  class="rounded-lg border border-line-strong bg-linen px-3 py-1.5 text-xs font-medium text-espresso cursor-pointer"
                >
                  {session() || evalActors() ? 'Manage Session' : 'Connect API'}
                </button>
              </div>
            </div>
          </div>
        </Show>
      </header>

      {/* Main workspace */}
      <main class="mx-auto w-full max-w-7xl flex-1 px-4 py-6 sm:px-6 sm:py-8 lg:px-8">
        <Show when={route() === 'dispatch'}>
          {/* Concise opening header */}
          <section class="mb-6 flex flex-col gap-4 md:flex-row md:items-end md:justify-between">
            <div class="max-w-2xl">
              <h1 class="text-3xl font-medium tracking-[-0.02em] text-espresso sm:text-4xl lg:text-[2.65rem] lg:leading-[1.12]">
                Dispatch in motion.
              </h1>
              <p class="mt-2.5 text-[15px] leading-relaxed text-mineral sm:text-base">
                Real-time order lifecycles, Redis Stream dispatch, live SSE rider tracking, surge cells, and tool-grounded support on a single Quarkus 4 native binary.
              </p>
            </div>

            <div class="flex flex-wrap items-center gap-2.5">
              <button
                type="button"
                class="ts-button"
                onClick={() => setAuthDrawerOpen(true)}
              >
                {evalActors() ? 'Manage Sandbox' : 'Spawn Eval Sandbox'}
              </button>
              <button
                type="button"
                onClick={() => navigate('orders')}
                class="inline-flex min-h-[2.75rem] items-center justify-center rounded-[0.65rem] border border-line-strong bg-linen px-4 py-2 text-sm font-medium text-espresso hover:bg-sand cursor-pointer"
              >
                Place Order
              </button>
              <Show when={evalActors() || session()}>
                <button
                  type="button"
                  onClick={() => setMode(mode() === 'live' ? 'sample' : 'live')}
                  class="inline-flex min-h-[2.75rem] items-center justify-center rounded-[0.65rem] border border-line bg-sand px-3.5 py-2 text-xs font-semibold text-espresso hover:bg-sand-strong cursor-pointer"
                >
                  {mode() === 'live' ? 'View Sample' : 'View Live'}
                </button>
              </Show>
            </div>
          </section>

          {/* Linked City Map + Order Inspector */}
          <section class="grid grid-cols-1 gap-5 lg:grid-cols-[minmax(0,1.62fr)_minmax(0,1fr)]">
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
          </section>

          {/* Verified Production Evidence & Live Readiness Probe */}
          <section class="mt-8 border-t border-line pt-7">
            <div class="flex flex-wrap items-end justify-between gap-4">
              <div>
                <h2 class="text-lg font-medium text-espresso">Verified backend numbers</h2>
                <p class="mt-1 text-sm text-mineral">
                  Measured on our 300-order / 100-rider load run and Mandrel 25 native 512 MB Docker build.
                </p>
              </div>
              <div class="flex flex-wrap items-center gap-2">
                <button
                  type="button"
                  disabled={readyBusy()}
                  onClick={probeReadiness}
                  class="rounded-lg border border-line-strong bg-linen px-3.5 py-2 text-xs font-medium text-espresso hover:bg-sand disabled:opacity-50 cursor-pointer"
                >
                  {readyBusy() ? 'Probing DB + Valkey…' : 'Probe DB & Valkey'}
                </button>
                <a
                  href={`${API_BASE_URL}/docs/`}
                  target="_blank"
                  rel="noreferrer"
                  class="inline-flex items-center gap-1.5 rounded-lg border border-line-strong bg-linen px-3.5 py-2 text-xs font-medium text-espresso hover:bg-sand"
                >
                  OpenAPI Docs <IconExternal />
                </a>
              </div>
            </div>

            <Show when={readyNote()}>
              {(note) => (
                <p class="mt-3 rounded-lg border border-sage/25 bg-sage-soft px-3.5 py-2 text-xs text-sage tabular-nums">
                  {note()}
                </p>
              )}
            </Show>

            <dl class="mt-5 grid grid-cols-2 gap-x-6 gap-y-5 border-y border-line py-5 sm:grid-cols-3 lg:grid-cols-5">
              <div>
                <dt class="text-xs text-mineral">300/100 load errors</dt>
                <dd class="mt-1 text-2xl font-semibold text-sage tabular-nums">0</dd>
              </div>
              <div>
                <dt class="text-xs text-mineral">Double-booking violations</dt>
                <dd class="mt-1 text-2xl font-semibold text-espresso tabular-nums">0</dd>
              </div>
              <div>
                <dt class="text-xs text-mineral">Over-capacity violations</dt>
                <dd class="mt-1 text-2xl font-semibold text-espresso tabular-nums">0</dd>
              </div>
              <div>
                <dt class="text-xs text-mineral">Native image size</dt>
                <dd class="mt-1 text-2xl font-semibold text-espresso tabular-nums">227 MB</dd>
              </div>
              <div>
                <dt class="text-xs text-mineral">Idle native RAM</dt>
                <dd class="mt-1 text-2xl font-semibold text-espresso tabular-nums">20.95 MiB</dd>
              </div>
            </dl>
          </section>
        </Show>

        <Show when={route() === 'orders'}>
          <OrdersView />
        </Show>

        <Show when={route() === 'rider'}>
          <RiderView />
        </Show>

        <Show when={route() === 'ops'}>
          <OpsView />
        </Show>
      </main>

      {/* Quiet footer */}
      <footer class="border-t border-line bg-parchment">
        <div class="mx-auto flex max-w-7xl flex-wrap items-center justify-between gap-3 px-4 py-5 text-xs text-mineral sm:px-6 lg:px-8">
          <div class="flex flex-wrap items-center gap-x-4 gap-y-1">
            <span>Tomato Dispatch · Quarkus 4 Native + SolidJS + Tailwind CSS</span>
            <span class="tabular-nums text-mineral-soft">API: {API_BASE_URL}</span>
          </div>
          <div class="flex flex-wrap items-center gap-4">
            <a
              href={`${API_BASE_URL}/docs/`}
              target="_blank"
              rel="noreferrer"
              class="hover:text-espresso"
            >
              Swagger UI
            </a>
            <a
              href="https://github.com/Push-IAO/project"
              target="_blank"
              rel="noreferrer"
              class="hover:text-espresso"
            >
              GitHub Repository
            </a>
            <a
              href="https://github.com/Push-IAO/project/blob/main/METRICS.md"
              target="_blank"
              rel="noreferrer"
              class="hover:text-espresso"
            >
              Metrics
            </a>
          </div>
        </div>
      </footer>

      <AuthDrawer open={authDrawerOpen()} onClose={() => setAuthDrawerOpen(false)} />
    </div>
  )
}

export default App
