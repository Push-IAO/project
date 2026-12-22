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
    <div class="min-w-0 overflow-hidden rounded-2xl border border-white/12 bg-obsidian shadow-2xl shadow-black/35">
      {/* Dark tactical map header */}
      <div class="flex flex-wrap items-center justify-between gap-2 border-b border-white/10 px-4 py-3 sm:px-5">
        <div class="flex flex-wrap items-center gap-2.5">
          <h2 class="text-sm font-semibold text-ivory">City Dispatch Grid</h2>
          <StatusPill tone={props.source === 'live' ? 'dark-sage' : 'dark-saffron'} dot>
            {props.source === 'live' ? 'Live API' : 'Sample preview'}
          </StatusPill>
        </div>
        <div class="flex flex-wrap items-center gap-3 text-xs text-ivory/65 tabular-nums">
          <span>{props.riders.filter((r) => r.online).length} online</span>
          <span>Updated {props.lastUpdated}</span>
        </div>
      </div>

      {/* Nocturnal architectural SVG map */}
      <div class="relative bg-obsidian">
        <svg
          viewBox={`0 0 ${VIEW_W} ${VIEW_H}`}
          class="block h-auto w-full select-none"
          role="img"
          aria-label="Interactive nocturnal city dispatch map showing restaurants, live riders, surge zones, and active delivery routes"
        >
          <defs>
            <pattern id="obs-grid" width="44" height="44" patternUnits="userSpaceOnUse">
              <path d="M 44 0 L 0 0 0 44" fill="none" stroke="rgba(250,246,239,0.055)" stroke-width="1" />
            </pattern>
            <pattern id="obs-blocks" width="14" height="14" patternUnits="userSpaceOnUse" patternTransform="rotate(35)">
              <line x1="0" y1="0" x2="0" y2="14" stroke="rgba(250,246,239,0.035)" stroke-width="1.5" />
            </pattern>
            <radialGradient id="obs-surge-high" cx="50%" cy="50%" r="50%">
              <stop offset="0%" stop-color="#e6a234" stop-opacity="0.34" />
              <stop offset="68%" stop-color="#e6a234" stop-opacity="0.12" />
              <stop offset="100%" stop-color="#e6a234" stop-opacity="0" />
            </radialGradient>
            <radialGradient id="obs-surge-mid" cx="50%" cy="50%" r="50%">
              <stop offset="0%" stop-color="#e6a234" stop-opacity="0.22" />
              <stop offset="100%" stop-color="#e6a234" stop-opacity="0" />
            </radialGradient>
          </defs>

          {/* Nocturnal slate base */}
          <rect width={VIEW_W} height={VIEW_H} fill="#121719" />
          <rect width={VIEW_W} height={VIEW_H} fill="url(#obs-grid)" />

          {/* Muted cardamom forest park polygons */}
          <path d="M 108 112 L 228 96 L 266 178 L 154 206 Z" fill="#1a2d26" stroke="rgba(70,181,139,0.18)" stroke-width="1" />
          <path d="M 608 326 L 742 308 L 764 416 L 640 434 Z" fill="#1a2d26" stroke="rgba(70,181,139,0.18)" stroke-width="1" />

          {/* Urban architectural block footprints */}
          <g fill="url(#obs-blocks)" stroke="rgba(250,246,239,0.06)" stroke-width="1">
            <rect x="310" y="64" width="118" height="72" rx="6" />
            <rect x="466" y="72" width="136" height="66" rx="6" />
            <rect x="130" y="268" width="144" height="84" rx="6" />
            <rect x="348" y="256" width="128" height="92" rx="6" />
            <rect x="524" y="218" width="112" height="78" rx="6" />
            <rect x="316" y="392" width="184" height="72" rx="6" />
          </g>

          {/* Deep slate water channel */}
          <path
            d="M -20 438 C 120 388, 224 446, 360 398 S 610 318, 880 356"
            fill="none"
            stroke="#1b3036"
            stroke-width="26"
            stroke-linecap="round"
          />
          <path
            d="M -20 438 C 120 388, 224 446, 360 398 S 610 318, 880 356"
            fill="none"
            stroke="rgba(125,180,192,0.28)"
            stroke-width="1.5"
            stroke-dasharray="8 8"
          />

          {/* Crisp chalk arterial roads */}
          <g fill="none" stroke="#283135" stroke-linecap="round">
            <path d="M -10 176 C 220 162, 470 218, 870 154" stroke-width="12" />
            <path d="M 164 -10 C 198 185, 290 302, 248 550" stroke-width="10" />
            <path d="M 488 -10 C 462 190, 520 326, 492 550" stroke-width="11" />
            <path d="M -10 322 C 260 288, 560 332, 870 264" stroke-width="9" />
            <path d="M 684 -10 L 626 550" stroke-width="8" />
          </g>
          <g fill="none" stroke="rgba(250,246,239,0.12)" stroke-width="1" stroke-dasharray="6 10">
            <path d="M -10 176 C 220 162, 470 218, 870 154" />
            <path d="M 488 -10 C 462 190, 520 326, 492 550" />
          </g>

          {/* Subtle district typography */}
          <g fill="rgba(250,246,239,0.26)" font-size="11" font-weight="600" letter-spacing="0.1em">
            <text x="148" y="150">CUBBON</text>
            <text x="532" y="128">INDIRANAGAR</text>
            <text x="364" y="314">MG CORRIDOR</text>
            <text x="564" y="454">KORAMANGALA</text>
          </g>

          {/* Saffron surge demand cells */}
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
                      fill={zone.multiplier >= 1.5 ? 'url(#obs-surge-high)' : 'url(#obs-surge-mid)'}
                    />
                    <circle
                      cx={p.x}
                      cy={p.y}
                      r={radius * 0.72}
                      fill="none"
                      stroke="rgba(230,162,52,0.48)"
                      stroke-width="1"
                      stroke-dasharray="4 5"
                    />
                    <text
                      x={p.x}
                      y={zone.multiplier >= 1.5 ? p.y - radius * 0.72 - 7 : p.y + radius * 0.72 + 15}
                      text-anchor="middle"
                      fill="#f0bd62"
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

          {/* Background inactive routes */}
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
                    stroke="rgba(250,246,239,0.22)"
                    stroke-width="1.6"
                    stroke-dasharray="5 5"
                  />
                </Show>
              )
            }}
          </For>

          {/* Primary & batched route arcs */}
          <For each={batchedGroupOrders()}>
            {(order, idx) => {
              const pickup = project(order.pickup_lat, order.pickup_lng)
              const dropoff = project(order.dropoff_lat, order.dropoff_lng)
              const isPrimary = () => idx() === 0
              const color = () => (isPrimary() ? '#e04a32' : '#e6a234')
              return (
                <g class="cursor-pointer" onClick={() => props.onSelectOrder(order.id)}>
                  <path
                    d={curvedPath(pickup.x, pickup.y, dropoff.x, dropoff.y, isPrimary() ? 28 : -24)}
                    fill="none"
                    stroke={color()}
                    stroke-width={isPrimary() ? 3.2 : 2.6}
                    stroke-linecap="round"
                    stroke-dasharray={order.status === 'READY' ? '7 6' : undefined}
                  />
                  <circle cx={dropoff.x} cy={dropoff.y} r="10" fill="#121719" stroke={color()} stroke-width="2.6" />
                  <circle cx={dropoff.x} cy={dropoff.y} r="3.4" fill={color()} />
                  <text
                    x={dropoff.x + 15}
                    y={dropoff.y + 4}
                    fill="#faf6ef"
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
                    fill="#faf6ef"
                    stroke="#121719"
                    stroke-width="2"
                  />
                  <rect x={p.x - 3} y={p.y - 3} width="6" height="6" rx="1" fill="#14110f" />
                  <text
                    x={p.x}
                    y={p.y + 23}
                    text-anchor="middle"
                    fill="#faf6ef"
                    font-size="11"
                    font-weight="600"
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
              const fill = () => (!rider.online ? '#5d6568' : assignedHere() ? '#e04a32' : '#46b58b')
              return (
                <g
                  class="cursor-pointer"
                  transform={`translate(${p.x.toFixed(1)}, ${p.y.toFixed(1)})`}
                  onClick={() => props.onSelectRider?.(rider.id)}
                >
                  <Show when={rider.online && assignedHere()}>
                    <circle r="13" fill="#e04a32" class="animate-rider-ping" />
                  </Show>
                  <circle r="10.5" fill={fill()} stroke="#121719" stroke-width="2.5" />
                  <text y="3.5" text-anchor="middle" fill="#121719" font-size="9.5" font-weight="700">
                    {rider.activeOrders}/{rider.capacity}
                  </text>
                  <g transform="translate(0, -19)">
                    <rect
                      x="-29"
                      y="-10"
                      width="58"
                      height="17"
                      rx="8.5"
                      fill="rgba(250,246,239,0.95)"
                    />
                    <text y="2" text-anchor="middle" fill="#14110f" font-size="10" font-weight="650">
                      {rider.label}
                    </text>
                  </g>
                </g>
              )
            }}
          </For>
        </svg>
      </div>

      {/* Footer order tabs & legend */}
      <div class="flex flex-col gap-3 border-t border-white/10 px-4 py-3 sm:px-5 lg:flex-row lg:items-center lg:justify-between">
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
                      ? 'border-vermilion bg-vermilion text-ivory'
                      : 'border-white/15 bg-white/5 text-ivory/80 hover:bg-white/12'
                  }`}
                >
                  {order.id.startsWith('sample-') ? order.id.slice(7) : order.id.slice(0, 8)}
                  {order.batch_group_id ? ' · batch' : ''}
                </button>
              )
            }}
          </For>
          <Show when={props.orders.length === 0}>
            <span class="text-xs text-ivory/60">No orders yet. Create one in Orders or launch the eval sandbox.</span>
          </Show>
        </div>

        <div class="flex flex-wrap items-center gap-x-4 gap-y-1 text-xs text-ivory/70">
          <span class="inline-flex items-center gap-1.5">
            <span class="h-2.5 w-2.5 rounded-[3px] bg-ivory" /> Kitchen
          </span>
          <span class="inline-flex items-center gap-1.5">
            <span class="h-2.5 w-2.5 rounded-full bg-mint" /> Free rider
          </span>
          <span class="inline-flex items-center gap-1.5">
            <span class="h-2.5 w-2.5 rounded-full bg-vermilion" /> Active leg
          </span>
          <span class="inline-flex items-center gap-1.5">
            <span class="h-2.5 w-2.5 rounded-full bg-gold" /> Surge zone
          </span>
          <Show when={selectedOrder()}>
            {(o) => (
              <span class="hidden text-ivory/50 tabular-nums xl:inline">
                {formatCoord(o().pickup_lat, o().pickup_lng)}
              </span>
            )}
          </Show>
        </div>
      </div>
    </div>
  )
}
