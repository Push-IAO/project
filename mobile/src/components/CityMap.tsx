import React, { useMemo } from 'react'
import { Pressable, ScrollView, Text, View } from 'react-native'
import Svg, {
  Circle,
  Defs,
  G,
  Line,
  Path,
  Pattern,
  RadialGradient,
  Rect,
  Stop,
  Text as SvgText,
} from 'react-native-svg'
import { formatCoord } from '../lib/format'
import type {
  OrderResponse,
  SampleRestaurantPin,
  SampleRiderPin,
  SampleSurgeZone,
} from '../lib/types'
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

export function CityMap({
  source,
  riders,
  restaurants,
  orders,
  surgeZones,
  selectedOrderId,
  lastUpdated,
  onSelectOrder,
  onSelectRider,
}: CityMapProps) {
  const selectedOrder = useMemo(
    () => orders.find((o) => o.id === selectedOrderId) ?? orders[0] ?? null,
    [orders, selectedOrderId],
  )

  const batchedGroupOrders = useMemo(() => {
    if (!selectedOrder?.batch_group_id) return selectedOrder ? [selectedOrder] : []
    return orders.filter((o) => o.batch_group_id === selectedOrder.batch_group_id)
  }, [orders, selectedOrder])

  const onlineCount = useMemo(() => riders.filter((r) => r.online).length, [riders])

  return (
    <View className="overflow-hidden rounded-2xl border border-white/15 bg-obsidian">
      {/* Header */}
      <View className="flex-row flex-wrap items-center justify-between gap-2 border-b border-white/10 px-4 py-3">
        <View className="flex-row items-center gap-2">
          <Text className="text-sm font-semibold text-ivory">City Dispatch Grid</Text>
          <StatusPill tone={source === 'live' ? 'dark-sage' : 'dark-saffron'} dot>
            {source === 'live' ? 'Live API' : 'Sample preview'}
          </StatusPill>
        </View>
        <View className="flex-row items-center gap-2.5">
          <Text className="text-[11px] text-ivory/65">{onlineCount} online</Text>
          <Text className="text-[11px] text-ivory/50">{lastUpdated}</Text>
        </View>
      </View>

      {/* Nocturnal SVG Map */}
      <View className="w-full bg-obsidian" style={{ aspectRatio: VIEW_W / VIEW_H }}>
        <Svg width="100%" height="100%" viewBox={`0 0 ${VIEW_W} ${VIEW_H}`}>
          <Defs>
            <Pattern id="obs-grid" width="44" height="44" patternUnits="userSpaceOnUse">
              <Path d="M 44 0 L 0 0 0 44" fill="none" stroke="rgba(250,246,239,0.055)" strokeWidth={1} />
            </Pattern>
            <Pattern id="obs-blocks" width="14" height="14" patternUnits="userSpaceOnUse" patternTransform="rotate(35)">
              <Line x1="0" y1="0" x2="0" y2="14" stroke="rgba(250,246,239,0.035)" strokeWidth={1.5} />
            </Pattern>
            <RadialGradient id="obs-surge-high" cx="50%" cy="50%" r="50%">
              <Stop offset="0%" stopColor="#e6a234" stopOpacity="0.34" />
              <Stop offset="68%" stopColor="#e6a234" stopOpacity="0.12" />
              <Stop offset="100%" stopColor="#e6a234" stopOpacity="0" />
            </RadialGradient>
            <RadialGradient id="obs-surge-mid" cx="50%" cy="50%" r="50%">
              <Stop offset="0%" stopColor="#e6a234" stopOpacity="0.22" />
              <Stop offset="100%" stopColor="#e6a234" stopOpacity="0" />
            </RadialGradient>
          </Defs>

          <Rect width={VIEW_W} height={VIEW_H} fill="#121719" />
          <Rect width={VIEW_W} height={VIEW_H} fill="url(#obs-grid)" />

          {/* Parks */}
          <Path d="M 108 112 L 228 96 L 266 178 L 154 206 Z" fill="#1a2d26" stroke="rgba(70,181,139,0.18)" strokeWidth={1} />
          <Path d="M 608 326 L 742 308 L 764 416 L 640 434 Z" fill="#1a2d26" stroke="rgba(70,181,139,0.18)" strokeWidth={1} />

          {/* Urban blocks */}
          <G fill="url(#obs-blocks)" stroke="rgba(250,246,239,0.06)" strokeWidth={1}>
            <Rect x="310" y="64" width="118" height="72" rx="6" />
            <Rect x="466" y="72" width="136" height="66" rx="6" />
            <Rect x="130" y="268" width="144" height="84" rx="6" />
            <Rect x="348" y="256" width="128" height="92" rx="6" />
            <Rect x="524" y="218" width="112" height="78" rx="6" />
            <Rect x="316" y="392" width="184" height="72" rx="6" />
          </G>

          {/* Canal */}
          <Path
            d="M -20 438 C 120 388, 224 446, 360 398 S 610 318, 880 356"
            fill="none"
            stroke="#1b3036"
            strokeWidth={26}
            strokeLinecap="round"
          />
          <Path
            d="M -20 438 C 120 388, 224 446, 360 398 S 610 318, 880 356"
            fill="none"
            stroke="rgba(125,180,192,0.28)"
            strokeWidth={1.5}
            strokeDasharray="8,8"
          />

          {/* Arterial roads */}
          <G fill="none" stroke="#283135" strokeLinecap="round">
            <Path d="M -10 176 C 220 162, 470 218, 870 154" strokeWidth={12} />
            <Path d="M 164 -10 C 198 185, 290 302, 248 550" strokeWidth={10} />
            <Path d="M 488 -10 C 462 190, 520 326, 492 550" strokeWidth={11} />
            <Path d="M -10 322 C 260 288, 560 332, 870 264" strokeWidth={9} />
            <Path d="M 684 -10 L 626 550" strokeWidth={8} />
          </G>
          <G fill="none" stroke="rgba(250,246,239,0.12)" strokeWidth={1} strokeDasharray="6,10">
            <Path d="M -10 176 C 220 162, 470 218, 870 154" />
            <Path d="M 488 -10 C 462 190, 520 326, 492 550" />
          </G>

          {/* District labels */}
          <SvgText x="148" y="150" fill="rgba(250,246,239,0.28)" fontSize={12} fontWeight="600">
            CUBBON
          </SvgText>
          <SvgText x="532" y="128" fill="rgba(250,246,239,0.28)" fontSize={12} fontWeight="600">
            INDIRANAGAR
          </SvgText>
          <SvgText x="364" y="314" fill="rgba(250,246,239,0.28)" fontSize={12} fontWeight="600">
            MG CORRIDOR
          </SvgText>
          <SvgText x="564" y="454" fill="rgba(250,246,239,0.28)" fontSize={12} fontWeight="600">
            KORAMANGALA
          </SvgText>

          {/* Surge demand zones */}
          {surgeZones
            .filter((z) => z.multiplier >= 1.25)
            .map((zone) => {
              const p = project(zone.lat, zone.lng)
              const radius = zone.multiplier >= 1.5 ? 118 : 92
              return (
                <G key={zone.cell_key}>
                  <Circle
                    cx={p.x}
                    cy={p.y}
                    r={radius}
                    fill={zone.multiplier >= 1.5 ? 'url(#obs-surge-high)' : 'url(#obs-surge-mid)'}
                  />
                  <Circle
                    cx={p.x}
                    cy={p.y}
                    r={radius * 0.72}
                    fill="none"
                    stroke="rgba(230,162,52,0.48)"
                    strokeWidth={1}
                    strokeDasharray="4,5"
                  />
                  <SvgText
                    x={p.x}
                    y={zone.multiplier >= 1.5 ? p.y - radius * 0.72 - 7 : p.y + radius * 0.72 + 16}
                    textAnchor="middle"
                    fill="#f0bd62"
                    fontSize={12}
                    fontWeight="600"
                  >
                    {zone.multiplier.toFixed(2)}× surge
                  </SvgText>
                </G>
              )
            })}

          {/* Inactive routes */}
          {orders.map((order) => {
            const isSel = batchedGroupOrders.some((b) => b.id === order.id)
            if (isSel || order.status === 'DELIVERED' || order.status === 'CANCELLED') return null
            const p1 = project(order.pickup_lat, order.pickup_lng)
            const p2 = project(order.dropoff_lat, order.dropoff_lng)
            return (
              <Path
                key={`bg-${order.id}`}
                d={curvedPath(p1.x, p1.y, p2.x, p2.y, 18)}
                fill="none"
                stroke="rgba(250,246,239,0.22)"
                strokeWidth={1.6}
                strokeDasharray="5,5"
              />
            )
          })}

          {/* Active & batched routes */}
          {batchedGroupOrders.map((order, idx) => {
            const pickup = project(order.pickup_lat, order.pickup_lng)
            const dropoff = project(order.dropoff_lat, order.dropoff_lng)
            const isPrimary = idx === 0
            const color = isPrimary ? '#e04a32' : '#e6a234'
            return (
              <G key={`active-${order.id}`} onPress={() => onSelectOrder(order.id)}>
                <Path
                  d={curvedPath(pickup.x, pickup.y, dropoff.x, dropoff.y, isPrimary ? 28 : -24)}
                  fill="none"
                  stroke={color}
                  strokeWidth={isPrimary ? 3.4 : 2.8}
                  strokeLinecap="round"
                  strokeDasharray={order.status === 'READY' ? '7,6' : undefined}
                />
                <Circle cx={dropoff.x} cy={dropoff.y} r={10} fill="#121719" stroke={color} strokeWidth={2.6} />
                <Circle cx={dropoff.x} cy={dropoff.y} r={3.4} fill={color} />
                <SvgText
                  x={dropoff.x + 15}
                  y={dropoff.y + 4}
                  fill="#faf6ef"
                  fontSize={12}
                  fontWeight="600"
                >
                  {batchedGroupOrders.length > 1 ? `Drop ${idx + 1}` : 'Dropoff'}
                </SvgText>
              </G>
            )
          })}

          {/* Restaurants */}
          {restaurants.map((rest) => {
            const p = project(rest.lat, rest.lng)
            return (
              <G key={rest.id}>
                <Rect
                  x={p.x - 9}
                  y={p.y - 9}
                  width={18}
                  height={18}
                  rx={4.5}
                  fill="#faf6ef"
                  stroke="#121719"
                  strokeWidth={2}
                />
                <Rect x={p.x - 3} y={p.y - 3} width={6} height={6} rx={1} fill="#14110f" />
                <SvgText
                  x={p.x}
                  y={p.y + 24}
                  textAnchor="middle"
                  fill="#faf6ef"
                  fontSize={12}
                  fontWeight="600"
                >
                  {rest.name}
                </SvgText>
              </G>
            )
          })}

          {/* Riders */}
          {riders.map((rider) => {
            const p = project(rider.lat, rider.lng)
            const assignedHere = selectedOrder?.rider_id === rider.id
            const fill = !rider.online ? '#5d6568' : assignedHere ? '#e04a32' : '#46b58b'
            return (
              <G
                key={rider.id}
                x={p.x}
                y={p.y}
                onPress={() => onSelectRider?.(rider.id)}
              >
                {rider.online && assignedHere ? (
                  <Circle r={19} fill="#e04a32" fillOpacity={0.28} />
                ) : null}
                <Circle r={11.5} fill={fill} stroke="#121719" strokeWidth={2.5} />
                <SvgText y={4} textAnchor="middle" fill="#121719" fontSize={10} fontWeight="700">
                  {rider.activeOrders}/{rider.capacity}
                </SvgText>
                <Rect x={-32} y={-30} width={64} height={18} rx={9} fill="rgba(250,246,239,0.95)" />
                <SvgText y={-17.5} textAnchor="middle" fill="#14110f" fontSize={11} fontWeight="600">
                  {rider.label}
                </SvgText>
              </G>
            )
          })}
        </Svg>
      </View>

      {/* Order selector chips & legend */}
      <View className="gap-2.5 border-t border-white/10 px-4 py-3">
        <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerClassName="flex-row gap-2">
          {orders.slice(0, 6).map((order) => {
            const active = order.id === selectedOrderId
            const label = order.id.startsWith('sample-') ? order.id.slice(7) : order.id.slice(0, 8)
            return (
              <Pressable
                key={order.id}
                onPress={() => onSelectOrder(order.id)}
                className={`rounded-full border px-3 py-1.5 ${
                  active ? 'border-vermilion bg-vermilion' : 'border-white/15 bg-white/5'
                }`}
              >
                <Text className={`text-xs font-medium ${active ? 'text-ivory' : 'text-ivory/80'}`}>
                  {label}
                  {order.batch_group_id ? ' · batch' : ''}
                </Text>
              </Pressable>
            )
          })}
          {orders.length === 0 ? (
            <Text className="text-xs text-ivory/60">No orders yet. Place one in Orders or launch the eval sandbox.</Text>
          ) : null}
        </ScrollView>

        <View className="flex-row flex-wrap items-center gap-x-4 gap-y-1">
          <LegendDot color="#faf6ef" label="Kitchen" square />
          <LegendDot color="#46b58b" label="Free rider" />
          <LegendDot color="#e04a32" label="Active leg" />
          <LegendDot color="#e6a234" label="Surge zone" />
          {selectedOrder ? (
            <Text className="text-[10px] text-ivory/45">
              {formatCoord(selectedOrder.pickup_lat, selectedOrder.pickup_lng)}
            </Text>
          ) : null}
        </View>
      </View>
    </View>
  )
}

function LegendDot({ color, label, square = false }: { color: string; label: string; square?: boolean }) {
  return (
    <View className="flex-row items-center gap-1.5">
      <View
        style={{ backgroundColor: color }}
        className={`h-2.5 w-2.5 ${square ? 'rounded-[3px]' : 'rounded-full'}`}
      />
      <Text className="text-[11px] text-ivory/70">{label}</Text>
    </View>
  )
}
