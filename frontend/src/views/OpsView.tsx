import { For, Show, createMemo, createSignal } from 'solid-js'
import { getDelays, getSurge } from '../lib/api'
import { delayLabel, formatClock, formatError, shortId } from '../lib/format'
import { CITY_CENTER, SAMPLE_DELAYS, SAMPLE_SURGE_ZONES } from '../lib/sampleData'
import { mode, session, setAuthDrawerOpen } from '../lib/store'
import type { DelayClassificationResponse, SurgeSnapshotResponse } from '../lib/types'
import { StatusPill } from '../components/StatusPill'

export function OpsView() {
  const [lat, setLat] = createSignal(CITY_CENTER.lat)
  const [lng, setLng] = createSignal(CITY_CENTER.lng)
  const [surge, setSurge] = createSignal<SurgeSnapshotResponse | null>(null)
  const [delays, setDelays] = createSignal<DelayClassificationResponse[]>(SAMPLE_DELAYS)
  const [reasonFilter, setReasonFilter] = createSignal('ALL')
  const [busy, setBusy] = createSignal(false)
  const [error, setError] = createSignal<string | null>(null)

  const isAdminLive = () => mode() === 'live' && session()?.role === 'ADMIN'

  const filteredDelays = createMemo(() => {
    const f = reasonFilter()
    if (f === 'ALL') return delays()
    return delays().filter((d) => d.reason_code === f)
  })

  const uniqueReasons = createMemo(() => {
    const set = new Set<string>(delays().map((d) => d.reason_code))
    return ['ALL', ...Array.from(set)]
  })

  async function probeSurge() {
    setError(null)
    if (!isAdminLive()) {
      setError('Admin JWT required for GET /api/ops/surge. Sign in as ADMIN to query live Redis surge cells.')
      return
    }
    setBusy(true)
    try {
      const res = await getSurge(lat(), lng(), session()!.token)
      setSurge(res.data)
    } catch (err) {
      setError(formatError(err))
    } finally {
      setBusy(false)
    }
  }

  async function loadDelays() {
    setError(null)
    if (!isAdminLive()) {
      setError('Admin JWT required for GET /api/support/delays. Showing labeled sample classifications below.')
      return
    }
    setBusy(true)
    try {
      const res = await getDelays(session()!.token, 50)
      setDelays(res.data)
    } catch (err) {
      setError(formatError(err))
    } finally {
      setBusy(false)
    }
  }

  return (
    <div class="space-y-6">
      <div class="flex flex-wrap items-end justify-between gap-3">
        <div>
          <h1 class="text-xl font-medium text-espresso">Operations, Surge & Delay Audit</h1>
          <p class="mt-1 text-sm text-mineral">
            Live geo-cell surge multipliers and deterministic delay classifications for ops teams.
          </p>
        </div>
        <div class="flex items-center gap-2">
          <StatusPill tone={isAdminLive() ? 'sage' : 'saffron'} dot>
            {isAdminLive() ? 'Admin live' : 'Sample preview'}
          </StatusPill>
          <Show when={!isAdminLive()}>
            <button
              type="button"
              onClick={() => setAuthDrawerOpen(true)}
              class="rounded-lg border border-line-strong bg-linen px-3 py-1.5 text-xs font-medium text-espresso hover:bg-sand cursor-pointer"
            >
              Sign in as Admin
            </button>
          </Show>
        </div>
      </div>

      <Show when={error()}>
        {(err) => (
          <p class="rounded-lg border border-saffron/30 bg-saffron-soft px-4 py-2.5 text-xs text-espresso">
            {err()}
          </p>
        )}
      </Show>

      {/* Surge Zone Probe */}
      <section class="surface-sheet p-5 sm:p-6">
        <div class="flex flex-wrap items-end justify-between gap-4">
          <div class="grid flex-1 gap-3 sm:max-w-md sm:grid-cols-2">
            <label class="block text-xs font-medium text-mineral">
              Zone latitude
              <input
                type="number"
                step="0.005"
                value={lat()}
                onInput={(e) => setLat(Number(e.currentTarget.value))}
                class="mt-1 w-full rounded-lg border border-line-strong bg-linen px-3 py-2 text-sm text-espresso tabular-nums"
              />
            </label>
            <label class="block text-xs font-medium text-mineral">
              Zone longitude
              <input
                type="number"
                step="0.005"
                value={lng()}
                onInput={(e) => setLng(Number(e.currentTarget.value))}
                class="mt-1 w-full rounded-lg border border-line-strong bg-linen px-3 py-2 text-sm text-espresso tabular-nums"
              />
            </label>
          </div>
          <button
            type="button"
            disabled={busy()}
            onClick={probeSurge}
            class="ts-button ts-button-dark"
          >
            Probe Surge Zone
          </button>
        </div>

        <Show
          when={surge()}
          fallback={
            <div class="mt-5 grid gap-3 sm:grid-cols-3">
              <For each={SAMPLE_SURGE_ZONES}>
                {(zone) => (
                  <div class="rounded-xl border border-line bg-sand/55 p-4">
                    <div class="flex items-center justify-between gap-2">
                      <span class="text-xs font-medium text-mineral tabular-nums">Cell {zone.cell_key}</span>
                      <StatusPill tone={zone.multiplier >= 1.5 ? 'tomato' : zone.multiplier >= 1.25 ? 'saffron' : 'sage'}>
                        {zone.multiplier.toFixed(2)}×
                      </StatusPill>
                    </div>
                    <div class="mt-3 flex items-baseline justify-between text-xs text-mineral tabular-nums">
                      <span>{zone.demand} ready orders</span>
                      <span>{zone.riders} riders</span>
                    </div>
                    <div class="mt-2 h-1.5 overflow-hidden rounded-full bg-sand-strong">
                      <div
                        class={`h-full rounded-full ${zone.multiplier >= 1.5 ? 'bg-tomato' : zone.multiplier >= 1.25 ? 'bg-saffron' : 'bg-sage'}`}
                        style={{ width: `${Math.min(100, (zone.demand / Math.max(1, zone.riders)) * 30)}%` }}
                      />
                    </div>
                  </div>
                )}
              </For>
            </div>
          }
        >
          {(snap) => (
            <div class="mt-5 grid gap-4 rounded-xl border border-line bg-sand/60 p-4 sm:grid-cols-4">
              <div>
                <p class="text-xs text-mineral">Cell key</p>
                <p class="mt-0.5 text-base font-semibold text-espresso tabular-nums">{snap().cell_key}</p>
              </div>
              <div>
                <p class="text-xs text-mineral">Ready demand</p>
                <p class="mt-0.5 text-base font-semibold text-espresso tabular-nums">{snap().ready_demand}</p>
              </div>
              <div>
                <p class="text-xs text-mineral">Available riders</p>
                <p class="mt-0.5 text-base font-semibold text-espresso tabular-nums">{snap().available_riders}</p>
              </div>
              <div>
                <p class="text-xs text-mineral">Surge multiplier</p>
                <p class="mt-0.5 text-base font-semibold text-tomato tabular-nums">
                  {snap().surge_multiplier.toFixed(2)}×
                </p>
              </div>
            </div>
          )}
        </Show>
      </section>

      {/* Delay Classifications Table */}
      <section class="surface-sheet overflow-hidden">
        <div class="flex flex-wrap items-center justify-between gap-3 border-b border-line px-5 py-4">
          <div class="flex flex-wrap items-center gap-2">
            <h2 class="text-sm font-semibold text-espresso">Classified Order Delays</h2>
            <span class="text-xs text-mineral tabular-nums">
              {filteredDelays().length} of {delays().length}
            </span>
          </div>
          <div class="flex flex-wrap items-center gap-2">
            <For each={uniqueReasons()}>
              {(r) => (
                <button
                  type="button"
                  onClick={() => setReasonFilter(r)}
                  class={`rounded-full border px-2.5 py-1 text-[11px] font-medium cursor-pointer ${
                    reasonFilter() === r
                      ? 'border-espresso bg-espresso text-linen'
                      : 'border-line bg-linen text-mineral hover:bg-sand'
                  }`}
                >
                  {r === 'ALL' ? 'All reasons' : delayLabel(r)}
                </button>
              )}
            </For>
            <button
              type="button"
              onClick={loadDelays}
              class="rounded-lg border border-line-strong bg-linen px-3 py-1 text-xs font-medium text-espresso hover:bg-sand cursor-pointer"
            >
              Refresh
            </button>
          </div>
        </div>

        <div class="overflow-x-auto">
          <table class="w-full min-w-[600px] text-left text-sm">
            <thead class="border-b border-line bg-sand/50 text-xs text-mineral">
              <tr>
                <th class="px-5 py-3 font-medium">Order</th>
                <th class="px-4 py-3 font-medium">Reason</th>
                <th class="px-4 py-3 font-medium">Explanation</th>
                <th class="px-4 py-3 font-medium text-right">Delay</th>
                <th class="px-5 py-3 font-medium text-right">Classified</th>
              </tr>
            </thead>
            <tbody class="divide-y divide-line">
              <For each={filteredDelays()}>
                {(row) => (
                  <tr class="hover:bg-sand/35">
                    <td class="px-5 py-3 font-medium text-espresso tabular-nums">
                      {shortId(row.order_id, 10)}
                    </td>
                    <td class="px-4 py-3">
                      <StatusPill
                        tone={
                          row.reason_code === 'ON_TIME'
                            ? 'sage'
                            : row.reason_code === 'DISPATCH_NO_RIDER'
                              ? 'tomato'
                              : 'saffron'
                        }
                      >
                        {delayLabel(row.reason_code)}
                      </StatusPill>
                    </td>
                    <td class="px-4 py-3 text-xs leading-relaxed text-mineral">
                      {row.explanation}
                    </td>
                    <td class="px-4 py-3 text-right text-xs font-medium text-espresso tabular-nums whitespace-nowrap">
                      {row.minutes_delayed.toFixed(1)} min
                    </td>
                    <td class="px-5 py-3 text-right text-xs text-mineral tabular-nums whitespace-nowrap">
                      {formatClock(row.classified_at)}
                    </td>
                  </tr>
                )}
              </For>
            </tbody>
          </table>
        </div>
      </section>
    </div>
  )
}
