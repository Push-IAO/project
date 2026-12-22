import { For, Show, createEffect, createMemo, createSignal, onCleanup } from 'solid-js'
import { acceptOffer, declineOffer, getRiderOffers, pingRiderLocation } from '../lib/api'
import { formatClock, formatCoord, formatError, shortId } from '../lib/format'
import { CITY_CENTER, SAMPLE_RIDERS_INITIAL } from '../lib/sampleData'
import {
  evalActors,
  mode,
  selectedRiderId,
  setAuthDrawerOpen,
  setSelectedRiderId,
  tokenForRider,
} from '../lib/store'
import type { RiderOfferItem } from '../lib/types'
import { StatusPill } from '../components/StatusPill'

const STEP_DEG = 0.0022

export function RiderView() {
  const [lat, setLat] = createSignal(CITY_CENTER.lat)
  const [lng, setLng] = createSignal(CITY_CENTER.lng)
  const [speedKmh, setSpeedKmh] = createSignal(24)
  const [autoPing, setAutoPing] = createSignal(false)
  const [lastPingAt, setLastPingAt] = createSignal<string | null>(null)
  const [activeCount, setActiveCount] = createSignal(0)
  const [offers, setOffers] = createSignal<RiderOfferItem[]>([])
  const [busy, setBusy] = createSignal(false)
  const [error, setError] = createSignal<string | null>(null)
  const [notice, setNotice] = createSignal<string | null>(null)
  const [nowMs, setNowMs] = createSignal(Date.now())

  const riders = createMemo(() => {
    const live = evalActors()?.riders
    if (live && live.length > 0) {
      return live.map((r, i) => ({
        id: r.id,
        label: `Rider ${i + 1} (${shortId(r.id, 6)})`,
        capacity: r.capacity,
      }))
    }
    return SAMPLE_RIDERS_INITIAL.map((r) => ({ id: r.id, label: r.label, capacity: r.capacity }))
  })

  // Keep expiry countdown bars ticking smoothly once per second.
  const tickTimer = window.setInterval(() => setNowMs(Date.now()), 1000)
  onCleanup(() => window.clearInterval(tickTimer))

  async function sendPing(nextLat = lat(), nextLng = lng()) {
    setError(null)
    if (mode() !== 'live') {
      setNotice('Sample mode — launch the eval sandbox to send real 5s GPS pings.')
      setLastPingAt(new Date().toISOString())
      return
    }
    const rid = selectedRiderId()
    const token = tokenForRider(rid)
    if (!token) {
      setAuthDrawerOpen(true)
      return
    }
    setBusy(true)
    try {
      const res = await pingRiderLocation(
        rid,
        { lat: nextLat, lng: nextLng, speed_kmh: speedKmh() },
        token,
      )
      setActiveCount(res.data.active_orders)
      setLastPingAt(res.data.last_seen_at)
      setNotice(`Ping stored in Valkey GEO (${res.elapsedMs} ms).`)
    } catch (err) {
      setError(formatError(err))
    } finally {
      setBusy(false)
    }
  }

  async function fetchOffers() {
    if (mode() !== 'live') return
    const rid = selectedRiderId()
    const token = tokenForRider(rid)
    if (!token) return
    try {
      const res = await getRiderOffers(rid, token)
      setOffers(res.data.offers)
    } catch (err) {
      setError(formatError(err))
    }
  }

  createEffect(
    () => autoPing() && mode() === 'live',
    (active) => {
      if (!active) return
      sendPing()
      fetchOffers()
      const id = window.setInterval(() => {
        sendPing()
        fetchOffers()
      }, 5000)
      return () => window.clearInterval(id)
    },
  )

  function nudge(dLat: number, dLng: number) {
    const nextLat = Number((lat() + dLat).toFixed(5))
    const nextLng = Number((lng() + dLng).toFixed(5))
    setLat(nextLat)
    setLng(nextLng)
    sendPing(nextLat, nextLng)
  }

  async function respondOffer(offerId: string, action: 'accept' | 'decline') {
    const rid = selectedRiderId()
    const token = tokenForRider(rid)
    if (!token) {
      setAuthDrawerOpen(true)
      return
    }
    setBusy(true)
    setError(null)
    try {
      if (action === 'accept') {
        const res = await acceptOffer(rid, offerId, token)
        setActiveCount(res.data.active_orders)
        setNotice(`Accepted offer ${shortId(offerId)} — active orders: ${res.data.active_orders}.`)
      } else {
        await declineOffer(rid, offerId, token)
        setNotice(`Declined offer ${shortId(offerId)}. Order re-enqueued for next rider.`)
      }
      await fetchOffers()
    } catch (err) {
      setError(formatError(err))
    } finally {
      setBusy(false)
    }
  }

  function secondsLeft(expiresIso: string): number {
    return Math.max(0, Math.round((Date.parse(expiresIso) - nowMs()) / 1000))
  }

  return (
    <div class="grid grid-cols-1 gap-6 lg:grid-cols-[minmax(0,1fr)_minmax(0,1.05fr)]">
      {/* Rider Location Ping Console */}
      <section class="surface-sheet min-w-0 p-5 sm:p-6">
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div>
            <h1 class="text-xl font-medium text-espresso">Rider Location Console</h1>
            <p class="mt-1 text-sm text-mineral">
              Stream 5-second GPS pings into Redis GEO via 1-RTT Lua. Riders silent for 60s automatically go offline.
            </p>
          </div>
          <StatusPill tone={autoPing() ? 'sage' : 'neutral'} dot>
            {autoPing() ? 'Auto-pinging 5s' : 'Paused'}
          </StatusPill>
        </div>

        <div class="mt-5 grid gap-3 sm:grid-cols-2">
          <label class="block text-xs font-medium text-mineral sm:col-span-2">
            Active rider
            <select
              value={selectedRiderId()}
              onChange={(e) => {
                setSelectedRiderId(e.currentTarget.value)
                setOffers([])
              }}
              class="mt-1 w-full rounded-lg border border-line-strong bg-linen px-3 py-2 text-sm text-espresso"
            >
              <For each={riders()}>
                {(r) => (
                  <option value={r.id}>
                    {r.label} — cap {r.capacity}
                  </option>
                )}
              </For>
            </select>
          </label>
          <label class="block text-xs font-medium text-mineral">
            Latitude
            <input
              type="number"
              step="0.0002"
              value={lat()}
              onInput={(e) => setLat(Number(e.currentTarget.value))}
              class="mt-1 w-full rounded-lg border border-line-strong bg-linen px-3 py-2 text-sm text-espresso tabular-nums"
            />
          </label>
          <label class="block text-xs font-medium text-mineral">
            Longitude
            <input
              type="number"
              step="0.0002"
              value={lng()}
              onInput={(e) => setLng(Number(e.currentTarget.value))}
              class="mt-1 w-full rounded-lg border border-line-strong bg-linen px-3 py-2 text-sm text-espresso tabular-nums"
            />
          </label>
        </div>

        <label class="mt-3 block text-xs font-medium text-mineral">
          Speed (km/h): <span class="font-semibold text-espresso tabular-nums">{speedKmh()}</span>
          <input
            type="range"
            min="5"
            max="55"
            value={speedKmh()}
            onInput={(e) => setSpeedKmh(Number(e.currentTarget.value))}
            class="mt-1.5 w-full accent-tomato"
          />
        </label>

        {/* Keyboard-friendly directional nudge pad */}
        <div class="mt-5 rounded-xl border border-line bg-sand/55 p-4">
          <div class="flex flex-wrap items-center justify-between gap-2 text-xs text-mineral">
            <span class="font-medium text-espresso">Move rider position</span>
            <span class="tabular-nums">{formatCoord(lat(), lng())}</span>
          </div>
          <div class="mt-3 grid max-w-[220px] grid-cols-3 gap-2">
            <span />
            <button
              type="button"
              onClick={() => nudge(STEP_DEG, 0)}
              class="rounded-lg border border-line-strong bg-linen py-2 text-xs font-semibold text-espresso hover:bg-sand cursor-pointer"
            >
              North
            </button>
            <span />
            <button
              type="button"
              onClick={() => nudge(0, -STEP_DEG)}
              class="rounded-lg border border-line-strong bg-linen py-2 text-xs font-semibold text-espresso hover:bg-sand cursor-pointer"
            >
              West
            </button>
            <button
              type="button"
              onClick={() => sendPing()}
              class="rounded-lg border border-tomato/30 bg-tomato-soft py-2 text-xs font-semibold text-tomato hover:bg-tomato/20 cursor-pointer"
            >
              Ping
            </button>
            <button
              type="button"
              onClick={() => nudge(0, STEP_DEG)}
              class="rounded-lg border border-line-strong bg-linen py-2 text-xs font-semibold text-espresso hover:bg-sand cursor-pointer"
            >
              East
            </button>
            <span />
            <button
              type="button"
              onClick={() => nudge(-STEP_DEG, 0)}
              class="rounded-lg border border-line-strong bg-linen py-2 text-xs font-semibold text-espresso hover:bg-sand cursor-pointer"
            >
              South
            </button>
            <span />
          </div>
        </div>

        <div class="mt-5 flex flex-wrap items-center justify-between gap-3 border-t border-line pt-4">
          <div class="text-xs text-mineral tabular-nums">
            Active orders: <strong class="text-espresso">{activeCount()}</strong> · Last ping:{' '}
            {lastPingAt() ? formatClock(lastPingAt()) : '—'}
          </div>
          <div class="flex flex-wrap gap-2">
            <button
              type="button"
              onClick={() => setAutoPing((v) => !v)}
              class={`rounded-lg border px-3.5 py-2 text-sm font-medium cursor-pointer ${
                autoPing()
                  ? 'border-sage/35 bg-sage-soft text-sage'
                  : 'border-line-strong bg-linen text-espresso hover:bg-sand'
              }`}
            >
              {autoPing() ? 'Stop 5s Pings' : 'Start 5s Pings'}
            </button>
            <button
              type="button"
              disabled={busy()}
              onClick={() => sendPing()}
              class="ts-button"
            >
              Send Ping
            </button>
          </div>
        </div>

        <Show when={error()}>
          {(err) => (
            <p class="mt-4 rounded-lg border border-tomato/25 bg-tomato-soft px-3 py-2 text-xs text-tomato">
              {err()}
            </p>
          )}
        </Show>
        <Show when={notice()}>
          {(msg) => (
            <p class="mt-4 rounded-lg border border-sage/25 bg-sage-soft px-3 py-2 text-xs text-sage">
              {msg()}
            </p>
          )}
        </Show>
      </section>

      {/* Active Offers Inbox */}
      <section class="surface-sheet flex flex-col overflow-hidden">
        <div class="flex flex-wrap items-center justify-between gap-2 border-b border-line px-5 py-3.5">
          <div>
            <h2 class="text-sm font-semibold text-espresso">Dispatch Offers</h2>
            <p class="text-xs text-mineral">
              Atomic 30-second offer window (zero-DB Redis fast path when empty).
            </p>
          </div>
          <button
            type="button"
            onClick={fetchOffers}
            class="rounded-lg border border-line-strong bg-linen px-3 py-1.5 text-xs font-medium text-espresso hover:bg-sand cursor-pointer"
          >
            Refresh Offers
          </button>
        </div>

        <div class="flex-1 divide-y divide-line">
          <For each={offers()}>
            {(offer) => {
              const left = () => secondsLeft(offer.expires_at)
              const pct = () => Math.min(100, (left() / 30) * 100)
              return (
                <div class="space-y-3 p-5">
                  <div class="flex flex-wrap items-start justify-between gap-2">
                    <div>
                      <p class="text-sm font-semibold text-espresso tabular-nums">
                        Order {shortId(offer.order_id, 12)}
                      </p>
                      <p class="mt-0.5 text-xs text-mineral tabular-nums">
                        {offer.distance_km.toFixed(2)} km away · Surge {offer.surge_multiplier.toFixed(2)}×
                        <Show when={offer.is_batched}>
                          {' '}
                          · Batched (+{offer.route_detour_km.toFixed(2)} km detour)
                        </Show>
                      </p>
                    </div>
                    <StatusPill tone={left() <= 8 ? 'tomato' : 'saffron'} dot>
                      {left()}s left
                    </StatusPill>
                  </div>

                  <div class="h-1.5 w-full overflow-hidden rounded-full bg-sand">
                    <div
                      class={`h-full rounded-full transition-all duration-700 ${left() <= 8 ? 'bg-tomato' : 'bg-saffron'}`}
                      style={{ width: `${pct()}%` }}
                    />
                  </div>

                  <div class="flex flex-wrap gap-2">
                    <button
                      type="button"
                      disabled={busy()}
                      onClick={() => respondOffer(offer.offer_id, 'accept')}
                      class="ts-button ts-button-sage flex-1"
                    >
                      Accept Offer
                    </button>
                    <button
                      type="button"
                      disabled={busy()}
                      onClick={() => respondOffer(offer.offer_id, 'decline')}
                      class="rounded-lg border border-tomato/30 bg-tomato-soft px-4 py-2 text-sm font-medium text-tomato hover:bg-tomato/20 disabled:opacity-50 cursor-pointer"
                    >
                      Decline
                    </button>
                  </div>
                </div>
              )
            }}
          </For>

          <Show when={offers().length === 0}>
            <div class="flex h-full min-h-[220px] flex-col items-start justify-center gap-2 p-6 text-sm text-mineral">
              <p class="font-medium text-espresso">No pending offers for this rider.</p>
              <p class="text-xs leading-relaxed">
                Keep pings running, place and pay an order, and mark it <strong class="text-espresso">READY</strong> to watch the async Redis Stream worker offer it here in real time.
              </p>
            </div>
          </Show>
        </div>
      </section>
    </div>
  )
}
