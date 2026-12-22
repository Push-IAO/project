import { For, Show, createMemo } from 'solid-js'
import { formatCoord } from '../lib/format'
import type { OrderResponse, SampleRestaurantPin, SampleRiderPin, SampleSurgeZone } from '../lib/types'
import { StatusPill } from './StatusPill'

interface CityMapProps {
  source: 'sample' | 'live'
  riders: SampleRiderPin[]
  restaurants: SampleRestaurantPin[]
  orders: OrderResponse[]
  surgeZones: SampleSurgeZone[]
  selectedOrderId: string
  lastUpdated: string
  onSelectOrder: (orderId: string) => void
  onSelectRider?: (riderId: string) => void
}

// Viewport bounds around central Bangalore (covers eval spawn jitter cleanly).
const BOUNDS = {
  minLat: 12.955,
  maxLat: 12.987,
  minLng: 77.581,
  maxLng: 77.615,
}

const VIEW_W = 860
const VIEW_H = 540

function project(lat: number, lng: number): { x: number; y: number } {
  const clampedLat = Math.min(BOUNDS.maxLat, Math.max(BOUNDS.minLat, lat))
  const clampedLng = Math.min(BOUNDS.maxLng, Math.max(BOUNDS.minLng, lng))
  const nx = (clampedLng - BOUNDS.minLng) / (BOUNDS.maxLng - BOUNDS.minLng)
  const ny = (clampedLat - BOUNDS.minLat) / (BOUNDS.maxLat - BOUNDS.minLat)
  return {
    x: 42 + nx * (VIEW_W - 84),
    y: 42 + (1 - ny) * (VIEW_H - 84),
  }
}

function curvedPath(x1: number, y1: number, x2: number, y2: number, bend = 28): string {
  const mx = (x1 + x2) / 2
  const my = (y1 + y2) / 2
  const dx = x2 - x1
  const dy = y2 - y1
  const len = Math.hypot(dx, dy) || 1
  const cx = mx - (dy / len) * bend
  const cy = my + (dx / len) * bend
  return `M ${x1.toFixed(1)} ${y1.toFixed(1)} Q ${cx.toFixed(1)} ${cy.toFixed(1)} ${x2.toFixed(1)} ${y2.toFixed(1)}`
}

export function CityMap(props: CityMapProps) {
  const selectedOrder = createMemo(() =>
    props.orders.find((o) => o.id === props.selectedOrderId) ?? props.orders[0] ?? null,
  )

  const batchedGroupOrders = createMemo(() => {
    const sel = selectedOrder()
    if (!sel?.batch_group_id) return sel ? [sel] : []
    return props.orders.filter((o) => o.batch_group_id === sel.batch_group_id)
  })

  return (
    <div class="surface-sheet min-w-0 overflow-hidden">
      <div class="flex flex-wrap items-center justify-between gap-2 border-b border-line px-4 py-3 sm:px-5">
        <div class="flex flex-wrap items-center gap-2.5">
          <h2 class="text-sm font-semibold text-espresso">City Dispatch Grid</h2>
          <StatusPill tone={props.source === 'live' ? 'sage' : 'saffron'} dot>
            {props.source === 'live' ? 'Live API' : 'Sample preview'}
          </StatusPill>
        </div>
        <div class="flex items-center gap-3 text-xs text-mineral tabular-nums">
          <span>{props.riders.filter((r) => r.online).length} online</span>
          <span>Updated {props.lastUpdated}</span>
        </div>
      </div>

      <div class="relative bg-[#efe9dc]">
        <svg
          viewBox={`0 0 ${VIEW_W} ${VIEW_H}`}
          class="block h-auto w-full select-none"
          role="img"
          aria-label="Interactive city dispatch map showing restaurants, online riders, surge zones, and active delivery routes"
        >
          <defs>
            <pattern id="minor-grid" width="44" height="44" patternUnits="userSpaceOnUse">
              <path d="M 44 0 L 0 0 0 44" fill="none" stroke="rgba(23,20,18,0.055)" stroke-width="1" />
            </pattern>
            <pattern id="block-hatch" width="12" height="12" patternUnits="userSpaceOnUse" patternTransform="rotate(35)">
              <line x1="0" y1="0" x2="0" y2="12" stroke="rgba(23,20,18,0.04)" stroke-width="1.5" />
            </pattern>
            <radialGradient id="surge-high" cx="50%" cy="50%" r="50%">
              <stop offset="0%" stop-color="#b86d0a" stop-opacity="0.28" />
              <stop offset="70%" stop-color="#b86d0a" stop-opacity="0.10" />
              <stop offset="100%" stop-color="#b86d0a" stop-opacity="0" />
            </radialGradient>
            <radialGradient id="surge-mid" cx="50%" cy="50%" r="50%">
              <stop offset="0%" stop-color="#b86d0a" stop-opacity="0.18" />
              <stop offset="100%" stop-color="#b86d0a" stop-opacity="0" />
            </radialGradient>
          </defs>

          {/* Warm cartographic base */}
          <rect width={VIEW_W} height={VIEW_H} fill="#efe9dc" />
          <rect width={VIEW_W} height={VIEW_H} fill="url(#minor-grid)" />

          {/* Subtle green park polygons */}
          <path d="M 108 112 L 228 96 L 266 178 L 154 206 Z" fill="#dde4d4" stroke="rgba(38,97,76,0.12)" stroke-width="1" />
          <path d="M 608 326 L 742 308 L 764 416 L 640 434 Z" fill="#dde4d4" stroke="rgba(38,97,76,0.12)" stroke-width="1" />

          {/* Architectural block footprints */}
          <g fill="url(#block-hatch)" stroke="rgba(23,20,18,0.05)" stroke-width="1">
            <rect x="310" y="64" width="118" height="72" rx="6" />
            <rect x="466" y="72" width="136" height="66" rx="6" />
            <rect x="130" y="268" width="144" height="84" rx="6" />
            <rect x="348" y="256" width="128" height="92" rx="6" />
            <rect x="524" y="218" width="112" height="78" rx="6" />
            <rect x="316" y="392" width="184" height="72" rx="6" />
          </g>

          {/* Soft canal / water channel */}
          <path
            d="M -20 438 C 120 388, 224 446, 360 398 S 610 318, 880 356"
            fill="none"
            stroke="#d4dfd9"
            stroke-width="26"
            stroke-linecap="round"
          />
          <path
            d="M -20 438 C 120 388, 224 446, 360 398 S 610 318, 880 356"
            fill="none"
            stroke="#bfd0c7"
            stroke-width="1.5"
            stroke-dasharray="8 8"
          />

          {/* Primary arterial roads */}
          <g fill="none" stroke="#fffaf1" stroke-linecap="round">
            <path d="M -10 176 C 220 162, 470 218, 870 154" stroke-width="11" />
            <path d="M 164 -10 C 198 185, 290 302, 248 550" stroke-width="9" />
            <path d="M 488 -10 C 462 190, 520 326, 492 550" stroke-width="10" />
            <path d="M -10 322 C 260 288, 560 332, 870 264" stroke-width="8" />
            <path d="M 684 -10 L 626 550" stroke-width="7" />
          </g>
          <g fill="none" stroke="rgba(23,20,18,0.08)" stroke-width="1">
            <path d="M -10 176 C 220 162, 470 218, 870 154" />
            <path d="M 488 -10 C 462 190, 520 326, 492 550" />
          </g>

          {/* Subtle district labels */}
          <g fill="rgba(89,82,76,0.52)" font-size="11" font-weight="500" letter-spacing="0.06em">
            <text x="150" y="150">CUBBON</text>
            <text x="536" y="128">INDIRANAGAR</text>
            <text x="366" y="314">MG CORRIDOR</text>
            <text x="568" y="454">KORAMANGALA</text>
          </g>

          {/* Surge demand geo-cells */}
          <For each={props.surgeZones}>
            {(zone) => {
              const p = project(zone.lat, zone.lng)
              const radius = zone.multiplier >= 1.5 ? 118 : zone.multiplier >= 1.25 ? 92 : 66
              return (
                <Show when={zone.multiplier >= 1.25}>
                  <g>
                    <circle
                      cx={p.x}
                      cy={p.y}
                      r={radius}
                      fill={zone.multiplier >= 1.5 ? 'url(#surge-high)' : 'url(#surge-mid)'}
                    />
                    <circle
                      cx={p.x}
                      cy={p.y}
                      r={radius * 0.72}
                      fill="none"
                      stroke="rgba(184,109,10,0.32)"
                      stroke-width="1"
                      stroke-dasharray="4 5"
                    />
                    <text
                      x={p.x}
                      y={zone.multiplier >= 1.5 ? p.y - radius * 0.72 - 6 : p.y + radius * 0.72 + 14}
                      text-anchor="middle"
                      fill="#8f5306"
                      font-size="11"
                      font-weight="600"
                    >
                      {zone.multiplier.toFixed(2)}× surge
                    </text>
                  </g>
                </Show>
              )
            }}
          </For>

          {/* Non-selected order routes */}
          <For each={props.orders}>
            {(order) => {
              const isSelected = () => batchedGroupOrders().some((b) => b.id === order.id)
              const p1 = project(order.pickup_lat, order.pickup_lng)
              const p2 = project(order.dropoff_lat, order.dropoff_lng)
              return (
                <Show when={!isSelected() && order.status !== 'DELIVERED' && order.status !== 'CANCELLED'}>
                  <path
                    d={curvedPath(p1.x, p1.y, p2.x, p2.y, 18)}
                    fill="none"
                    stroke="rgba(23,20,18,0.22)"
                    stroke-width="1.6"
                    stroke-dasharray="5 5"
                  />
                </Show>
              )
            }}
          </For>

          {/* Highlighted route arcs (supports 2-order batch chains) */}
          <For each={batchedGroupOrders()}>
            {(order, idx) => {
              const pickup = project(order.pickup_lat, order.pickup_lng)
              const dropoff = project(order.dropoff_lat, order.dropoff_lng)
              const isPrimary = () => idx() === 0
              return (
                <g class="cursor-pointer" onClick={() => props.onSelectOrder(order.id)}>
                  <path
                    d={curvedPath(pickup.x, pickup.y, dropoff.x, dropoff.y, isPrimary() ? 28 : -24)}
                    fill="none"
                    stroke={isPrimary() ? '#c93824' : '#b86d0a'}
                    stroke-width={isPrimary() ? 3 : 2.4}
                    stroke-linecap="round"
                    stroke-dasharray={order.status === 'READY' ? '7 6' : undefined}
                  />
                  {/* Dropoff target ring */}
                  <circle cx={dropoff.x} cy={dropoff.y} r="10" fill="#fffdf9" stroke={isPrimary() ? '#c93824' : '#b86d0a'} stroke-width="2.5" />
                  <circle cx={dropoff.x} cy={dropoff.y} r="3.4" fill={isPrimary() ? '#c93824' : '#b86d0a'} />
                  <text
                    x={dropoff.x + 14}
                    y={dropoff.y + 4}
                    fill="#171412"
                    font-size="11"
                    font-weight="600"
                  >
                    {batchedGroupOrders().length > 1 ? `Drop ${idx() + 1}` : 'Dropoff'}
                  </text>
                </g>
              )
            }}
          </For>

          {/* Restaurants */}
          <For each={props.restaurants}>
            {(rest) => {
              const p = project(rest.lat, rest.lng)
              return (
                <g>
                  <rect
                    x={p.x - 9}
                    y={p.y - 9}
                    width="18"
                    height="18"
                    rx="4.5"
                    fill="#171412"
                    stroke="#fffdf9"
                    stroke-width="2"
                  />
                  <rect x={p.x - 3} y={p.y - 3} width="6" height="6" rx="1" fill="#f6f2ea" />
                  <text
                    x={p.x}
                    y={p.y + 23}
                    text-anchor="middle"
                    fill="#171412"
                    font-size="11"
                    font-weight="550"
                  >
                    {rest.name}
                  </text>
                </g>
              )
            }}
          </For>

          {/* Live riders */}
          <For each={props.riders}>
            {(rider) => {
              const p = project(rider.lat, rider.lng)
              const assignedHere = () => selectedOrder()?.rider_id === rider.id
              const fill = () => (!rider.online ? '#8a8279' : assignedHere() ? '#c93824' : '#26614c')
              return (
                <g
                  class="cursor-pointer"
                  transform={`translate(${p.x.toFixed(1)}, ${p.y.toFixed(1)})`}
                  onClick={() => props.onSelectRider?.(rider.id)}
                >
                  <Show when={rider.online && assignedHere()}>
                    <circle r="13" fill="#c93824" class="animate-rider-ping" />
                  </Show>
                  <circle r="10.5" fill={fill()} stroke="#fffdf9" stroke-width="2.5" />
                  <text
                    y="3.5"
                    text-anchor="middle"
                    fill="#fffdf9"
                    font-size="9.5"
                    font-weight="700"
                  >
                    {rider.activeOrders}/{rider.capacity}
                  </text>
                  <g transform="translate(0, -19)">
                    <rect
                      x="-28"
                      y="-10"
                      width="56"
                      height="17"
                      rx="8.5"
                      fill="rgba(255,253,249,0.92)"
                      stroke="rgba(23,20,18,0.12)"
                      stroke-width="1"
                    />
                    <text
                      y="2"
                      text-anchor="middle"
                      fill="#171412"
                      font-size="10"
                      font-weight="600"
                    >
                      {rider.label}
                    </text>
                  </g>
                </g>
              )
            }}
          </For>
        </svg>
      </div>

      {/* Keyboard-accessible order switcher & compact map legend */}
      <div class="flex flex-col gap-3 border-t border-line px-4 py-3 sm:px-5 lg:flex-row lg:items-center lg:justify-between">
        <div class="flex flex-wrap items-center gap-1.5" role="tablist" aria-label="Select active order on map">
          <For each={props.orders.slice(0, 6)}>
            {(order) => {
              const active = () => order.id === props.selectedOrderId
              return (
                <button
                  type="button"
                  role="tab"
                  aria-selected={active() ? 'true' : 'false'}
                  onClick={() => props.onSelectOrder(order.id)}
                  class={`max-w-full rounded-full border px-3 py-1 text-xs font-medium transition tabular-nums cursor-pointer ${
                    active()
                      ? 'border-espresso bg-espresso text-linen'
                      : 'border-line bg-linen text-espresso hover:bg-sand'
                  }`}
                >
                  {order.id.startsWith('sample-') ? order.id.slice(7) : order.id.slice(0, 8)}
                  {order.batch_group_id ? ' · batch' : ''}
                </button>
              )
            }}
          </For>
          <Show when={props.orders.length === 0}>
            <span class="text-xs text-mineral">No orders yet. Create one in Orders or launch the eval sandbox.</span>
          </Show>
        </div>

        <div class="flex flex-wrap items-center gap-x-4 gap-y-1 text-xs text-mineral">
          <span class="inline-flex items-center gap-1.5">
            <span class="h-2.5 w-2.5 rounded-[3px] bg-espresso" /> Kitchen
          </span>
          <span class="inline-flex items-center gap-1.5">
            <span class="h-2.5 w-2.5 rounded-full bg-sage" /> Free rider
          </span>
          <span class="inline-flex items-center gap-1.5">
            <span class="h-2.5 w-2.5 rounded-full bg-tomato" /> Active leg
          </span>
          <span class="inline-flex items-center gap-1.5">
            <span class="h-2.5 w-2.5 rounded-full bg-saffron/60" /> Surge zone
          </span>
          <Show when={selectedOrder()}>
            {(o) => (
              <span class="hidden text-mineral-soft tabular-nums xl:inline">
                {formatCoord(o().pickup_lat, o().pickup_lng)}
              </span>
            )}
          </Show>
        </div>
      </div>
    </div>
  )
}
