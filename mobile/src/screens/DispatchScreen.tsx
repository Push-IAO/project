import React, { useEffect, useMemo, useState } from 'react'
import { Linking, Pressable, ScrollView, Text, View } from 'react-native'
import { API_BASE_URL, checkHealthReady } from '../lib/api'
import { formatClock, shortId } from '../lib/format'
import {
  SAMPLE_RESTAURANTS,
  SAMPLE_RIDERS_INITIAL,
  SAMPLE_SURGE_ZONES,
} from '../lib/sampleData'
import { useAppStore } from '../lib/store'
import type { SampleRiderPin } from '../lib/types'
import { getInstalledVersion } from '../lib/updater'
import { BrandMark, IconArrowRight, IconExternal } from '../components/Icons'
import { CityMap } from '../components/CityMap'
import { OrderInspector } from '../components/OrderInspector'

const API_CONTRACT_ROWS: Array<{
  method: 'GET' | 'POST'
  path: string
  auth: string
  purpose: string
}> = [
  { method: 'POST', path: '/api/auth/register · /login', auth: 'Public', purpose: 'Register actor or mint HS256 JWT' },
  { method: 'POST', path: '/api/orders', auth: 'CUSTOMER / ADMIN', purpose: 'Idempotent order creation (Idempotency-Key)' },
  { method: 'GET', path: '/api/orders/{id}', auth: 'Owner / Rider / ADMIN', purpose: 'Order state, total, live point, dynamic ETA' },
  { method: 'POST', path: '/api/orders/{id}/status', auth: 'Role-gated', purpose: 'Legal transitions & cancellation rules' },
  { method: 'GET', path: '/api/orders/{id}/track', auth: 'Bearer or ?token=', purpose: 'Unbuffered SSE stream (fallback 3s poll)' },
  { method: 'POST', path: '/api/riders/{id}/location', auth: 'RIDER / ADMIN', purpose: '1-RTT Lua GEO ping (60s silence → offline)' },
  { method: 'GET', path: '/api/riders/{id}/offers', auth: 'RIDER / ADMIN', purpose: 'Zero-DB Redis fast-path pending offers' },
  { method: 'POST', path: '/api/riders/{id}/offers/{offerId}/accept', auth: 'RIDER / ADMIN', purpose: 'Orders-first lock atomic accept' },
  { method: 'POST', path: '/api/riders/{id}/offers/{offerId}/decline', auth: 'RIDER / ADMIN', purpose: 'Decline & re-enqueue order immediately' },
  { method: 'POST', path: '/api/payments/webhook', auth: 'HMAC X-Signature', purpose: 'Single-tx audit + auto-accept PLACED → ACCEPTED' },
  { method: 'POST', path: '/api/support/ask', auth: 'Participant / ADMIN', purpose: 'Tool-grounded Gemini + AiCallGuard fallback' },
  { method: 'GET', path: '/api/ops/surge · /api/support/delays', auth: 'ADMIN', purpose: 'Live geo-cell surge & delay classifications' },
  { method: 'POST', path: '/api/eval/actors', auth: 'EVAL_MODE_ENABLED', purpose: 'Automated test actor provisioning hook' },
]

export function DispatchScreen({ onCheckUpdates }: { onCheckUpdates: () => void }) {
  const {
    mode,
    setMode,
    evalActors,
    session,
    activeOrders,
    selectedOrderId,
    setSelectedOrderId,
    setSelectedRiderId,
    setActiveTab,
    navigateDoc,
    setAuthModalOpen,
  } = useAppStore()

  const [sampleRiders, setSampleRiders] = useState<SampleRiderPin[]>(SAMPLE_RIDERS_INITIAL)
  const [lastUpdated, setLastUpdated] = useState(formatClock(new Date().toISOString()))
  const [readyNote, setReadyNote] = useState<string | null>(null)
  const [readyBusy, setReadyBusy] = useState(false)

  useEffect(() => {
    const timer = setInterval(() => {
      if (mode !== 'sample') return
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
    }, 1500)
    return () => clearInterval(timer)
  }, [mode])

  const mapRiders = useMemo<SampleRiderPin[]>(() => {
    if (mode === 'sample') return sampleRiders
    const liveEa = evalActors?.riders ?? []
    return liveEa.map((r, i) => {
      const matched = activeOrders.find((o) => o.rider_id === r.id && o.rider_location)
      const angle = (i / Math.max(1, liveEa.length)) * Math.PI * 2
      return {
        id: r.id,
        label: `R${i + 1}`,
        lat: matched?.rider_location?.lat ?? 12.9716 + Math.sin(angle) * 0.008,
        lng: matched?.rider_location?.lng ?? 77.5946 + Math.cos(angle) * 0.008,
        heading: 0,
        activeOrders: activeOrders.filter(
          (o) => o.rider_id === r.id && o.status !== 'DELIVERED' && o.status !== 'CANCELLED',
        ).length,
        capacity: r.capacity,
        online: matched?.rider_location?.online ?? true,
        progress: 0,
        speed: 0,
      }
    })
  }, [mode, sampleRiders, evalActors, activeOrders])

  const mapRestaurants = useMemo(() => {
    if (mode === 'sample') return SAMPLE_RESTAURANTS
    const liveEa = evalActors?.restaurants ?? []
    return liveEa.map((r, i) => ({
      id: r.id,
      name: `K${i + 1} (${shortId(r.id, 4)})`,
      lat: 12.9716 + (i % 2 === 0 ? 1 : -1) * 0.004 * (i + 1),
      lng: 77.5946 + (i % 2 === 0 ? -1 : 1) * 0.005,
    }))
  }, [mode, evalActors])

  const selectedOrder = useMemo(
    () => activeOrders.find((o) => o.id === selectedOrderId) ?? activeOrders[0] ?? null,
    [activeOrders, selectedOrderId],
  )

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

  const walkthrough = [
    {
      title: 'Spawn live actors',
      body: 'Provision riders, kitchens, and customers with real HS256 JWTs near Bangalore via POST /api/eval/actors.',
      actionLabel: 'Open Sandbox',
      onPress: () => setAuthModalOpen(true),
    },
    {
      title: 'Place an idempotent order',
      body: 'Submit items with an Idempotency-Key and replay it to verify zero duplicate rows.',
      actionLabel: 'Open Orders',
      onPress: () => setActiveTab('orders'),
    },
    {
      title: 'Pay via signed webhook',
      body: 'Copy the external curl snippet to sign payment.succeeded and auto-accept PLACED → ACCEPTED.',
      actionLabel: 'View Snippet',
      onPress: () => setActiveTab('orders'),
    },
    {
      title: 'Stream 5s pings & accept',
      body: 'Move riders across Valkey GEO via 1-RTT Lua and accept 30s atomic offers.',
      actionLabel: 'Open Rider',
      onPress: () => setActiveTab('rider'),
    },
    {
      title: 'Track live & ask AI support',
      body: 'Follow real-time coordinates over SSE (or 3s polling fallback) and query tool-grounded Gemini.',
      actionLabel: 'Read Architecture',
      onPress: () => navigateDoc('architecture'),
    },
    {
      title: 'In-app self-updates',
      body: `Installed version v${getInstalledVersion()}. New Android APK releases trigger a push notification and in-app installer popup.`,
      actionLabel: 'Check for Updates',
      onPress: onCheckUpdates,
    },
  ]

  return (
    <ScrollView className="flex-1 bg-parchment" contentContainerClassName="pb-6">
      {/* BAND 1 — Dark Basalt Hero + Map + Order Inspector */}
      <View className="bg-basalt px-4 pb-8 pt-5">
        <Text className="text-[30px] font-medium leading-[34px] tracking-tight text-ivory">
          50,000 orders a day.
        </Text>
        <Text className="text-[30px] font-medium leading-[34px] tracking-tight text-gold">
          Zero double bookings.
        </Text>
        <Text className="mt-3 text-sm leading-5 text-ivory/75">
          Live food-delivery dispatch console powered by Quarkus 4 native, Valkey GEO + Lua atomic reservations, Neon PostgreSQL, SSE tracking, and tool-grounded Gemini support.
        </Text>

        <View className="mt-4 flex-row flex-wrap gap-2.5">
          <Pressable
            onPress={() => setAuthModalOpen(true)}
            className="rounded-xl bg-vermilion px-4 py-3"
          >
            <Text className="text-sm font-semibold text-ivory">
              {evalActors ? 'Manage Sandbox' : 'Spawn Eval Sandbox'}
            </Text>
          </Pressable>
          <Pressable
            onPress={() => navigateDoc('architecture')}
            className="flex-row items-center gap-1.5 rounded-xl border border-white/20 bg-white/10 px-4 py-3"
          >
            <Text className="text-sm font-medium text-ivory">Read Docs</Text>
            <IconArrowRight size={14} color="#faf6ef" />
          </Pressable>
          {evalActors || session ? (
            <Pressable
              onPress={() => setMode(mode === 'live' ? 'sample' : 'live')}
              className="rounded-xl border border-gold/40 bg-gold/15 px-3.5 py-3"
            >
              <Text className="text-xs font-semibold text-gold">
                {mode === 'live' ? 'View Sample' : 'View Live'}
              </Text>
            </Pressable>
          ) : null}
        </View>

        <View className="mt-5 gap-4">
          <CityMap
            source={mode}
            riders={mapRiders}
            restaurants={mapRestaurants}
            orders={activeOrders}
            surgeZones={mode === 'sample' ? SAMPLE_SURGE_ZONES : []}
            selectedOrderId={selectedOrderId}
            lastUpdated={lastUpdated}
            onSelectOrder={setSelectedOrderId}
            onSelectRider={(rid) => {
              setSelectedRiderId(rid)
              const match = activeOrders.find((o) => o.rider_id === rid)
              if (match) setSelectedOrderId(match.id)
            }}
          />

          <OrderInspector order={selectedOrder} onOpenAuth={() => setAuthModalOpen(true)} />
        </View>
      </View>

      {/* BAND 2 — Sunlit Warm Ivory Guide */}
      <View className="bg-ivory px-4 py-9">
        <View className="flex-row flex-wrap items-end justify-between gap-2">
          <View className="flex-1">
            <Text className="text-2xl font-medium tracking-tight text-espresso">
              Everything you can test right here
            </Text>
            <Text className="mt-1.5 text-sm leading-5 text-mineral">
              Follow the real order lifecycle from idempotent creation to signed payment, async dispatch, and live tracking.
            </Text>
          </View>
        </View>

        <View className="mt-6 gap-5 border-t border-espresso/15 pt-5">
          {walkthrough.map((step) => (
            <View key={step.title} className="border-b border-espresso/10 pb-4">
              <Text className="text-base font-semibold text-espresso">{step.title}</Text>
              <Text className="mt-1 text-sm leading-5 text-mineral">{step.body}</Text>
              <Pressable onPress={step.onPress} className="mt-2.5 flex-row items-center gap-1.5 self-start">
                <Text className="text-sm font-semibold text-tomato">{step.actionLabel}</Text>
                <IconArrowRight size={13} color="#c93824" />
              </Pressable>
            </View>
          ))}
        </View>
      </View>

      {/* BAND 3 — Deep Cardamom Forest Proof Band */}
      <View className="bg-forest px-4 py-9">
        <Text className="text-2xl font-medium tracking-tight text-ivory">
          Built for free-tier limits, verified under load
        </Text>
        <Text className="mt-1.5 text-sm leading-5 text-ivory/75">
          Exact numbers from our 300-order / 100-rider load run, 19/19 live Neon + Valkey suite, and Mandrel 25 native 512 MB Docker build.
        </Text>

        <View className="mt-4 flex-row flex-wrap gap-2.5">
          <Pressable
            disabled={readyBusy}
            onPress={() => void probeReadiness()}
            className={`rounded-xl border border-mint/40 bg-mint/15 px-3.5 py-2.5 ${readyBusy ? 'opacity-60' : ''}`}
          >
            <Text className="text-xs font-semibold text-mint">
              {readyBusy ? 'Probing DB + Valkey…' : 'Probe Live DB & Valkey'}
            </Text>
          </Pressable>
          <Pressable
            onPress={() => navigateDoc('metrics')}
            className="flex-row items-center gap-1.5 rounded-xl border border-white/20 bg-white/10 px-3.5 py-2.5"
          >
            <Text className="text-xs font-medium text-ivory">View Metrics Doc</Text>
            <IconArrowRight size={12} color="#faf6ef" />
          </Pressable>
        </View>

        {readyNote ? (
          <View className="mt-3 rounded-xl border border-mint/30 bg-forest-soft px-3.5 py-2.5">
            <Text className="text-xs text-mint">{readyNote}</Text>
          </View>
        ) : null}

        <View className="mt-6 flex-row flex-wrap gap-y-5 border-y border-white/15 py-6">
          <MetricStat label="300/100 load errors" value="0" color="#46b58b" />
          <MetricStat label="Double-booking races" value="0" color="#faf6ef" />
          <MetricStat label="Over-capacity assigns" value="0" color="#faf6ef" />
          <MetricStat label="Native image size" value="227 MB" color="#e6a234" />
          <MetricStat label="Idle native RAM" value="20.95 MiB" color="#e6a234" />
        </View>

        <View className="mt-5 gap-4">
          <PillarNote
            title="Atomic 1-RTT Lua + V3 index"
            body="Pending offers count toward rider capacity inside RESERVE_RIDER_OFFER. Postgres enforces one live pending offer and one accepted rider per order."
          />
          <PillarNote
            title="Virtual threads + zero-DB hot paths"
            body="Bounded Java 25 virtual-thread dispatch workers plus 9 @RunOnVirtualThread routes. Rider pings take 1 Redis RTT and 0 Postgres queries."
          />
          <PillarNote
            title="Guarded AI + bounded streams"
            body="Zero-dependency AiCallGuard circuit breaker protects Gemini quota with deterministic fallbacks. Streams cap memory via MAXLEN ~ 10000."
          />
        </View>
      </View>

      {/* BAND 4 — Parchment API Contract Reference */}
      <View className="bg-parchment px-4 py-9">
        <Text className="text-2xl font-medium tracking-tight text-espresso">API Contract Overview</Text>
        <Text className="mt-1.5 text-sm text-mineral">
          One consistent ApiErrorResponse format with request_id correlation across every route.
        </Text>

        <View className="mt-4 flex-row flex-wrap gap-2">
          <Pressable
            onPress={() => navigateDoc('backend-api')}
            className="rounded-xl border border-espresso/20 bg-linen px-3.5 py-2"
          >
            <Text className="text-xs font-semibold text-espresso">Full API Docs</Text>
          </Pressable>
          <Pressable
            onPress={() => void Linking.openURL(`${API_BASE_URL}/docs/`)}
            className="flex-row items-center gap-1.5 rounded-xl bg-basalt px-3.5 py-2"
          >
            <Text className="text-xs font-semibold text-ivory">Live Swagger UI</Text>
            <IconExternal size={12} color="#faf6ef" />
          </Pressable>
        </View>

        <ScrollView horizontal showsHorizontalScrollIndicator className="mt-4 rounded-2xl border border-espresso/15 bg-linen">
          <View>
            <View className="flex-row border-b border-espresso/10 bg-sand/70 px-3 py-2.5">
              <Text className="w-16 text-[11px] font-semibold text-mineral">Method</Text>
              <Text className="w-64 text-[11px] font-semibold text-mineral">Endpoint</Text>
              <Text className="w-36 text-[11px] font-semibold text-mineral">Auth</Text>
              <Text className="w-72 text-[11px] font-semibold text-mineral">Behavior</Text>
            </View>
            {API_CONTRACT_ROWS.map((row) => (
              <View key={row.path} className="flex-row items-center border-b border-espresso/10 px-3 py-2.5">
                <View className="w-16">
                  <View
                    className={`self-start rounded px-2 py-0.5 ${
                      row.method === 'POST' ? 'bg-tomato/15' : 'bg-sage/15'
                    }`}
                  >
                    <Text
                      className={`text-[10px] font-bold ${
                        row.method === 'POST' ? 'text-tomato' : 'text-sage'
                      }`}
                    >
                      {row.method}
                    </Text>
                  </View>
                </View>
                <Text className="w-64 pr-2 text-xs font-semibold text-espresso">{row.path}</Text>
                <Text className="w-36 pr-2 text-[11px] text-mineral">{row.auth}</Text>
                <Text className="w-72 text-[11px] text-mineral">{row.purpose}</Text>
              </View>
            ))}
          </View>
        </ScrollView>
      </View>

      {/* Footer */}
      <View className="border-t border-white/10 bg-basalt px-4 py-6">
        <View className="flex-row items-center gap-2">
          <BrandMark size={18} color="#e04a32" />
          <Text className="text-xs font-semibold text-ivory">Tomato Dispatch</Text>
          <Text className="text-xs text-ivory/50">· v{getInstalledVersion()}</Text>
        </View>
        <Text className="mt-1.5 text-[11px] text-ivory/55">{API_BASE_URL}</Text>
        <View className="mt-3 flex-row flex-wrap gap-4">
          <Pressable onPress={() => setActiveTab('docs')}>
            <Text className="text-xs text-ivory/75">Docs Library</Text>
          </Pressable>
          <Pressable onPress={onCheckUpdates}>
            <Text className="text-xs text-gold">Check Updates</Text>
          </Pressable>
          <Pressable onPress={() => void Linking.openURL('https://github.com/Push-IAO/project')}>
            <Text className="text-xs text-ivory/75">GitHub</Text>
          </Pressable>
          <Pressable onPress={() => void Linking.openURL('https://push-iao.github.io/project/')}>
            <Text className="text-xs text-ivory/75">Web Console</Text>
          </Pressable>
        </View>
      </View>
    </ScrollView>
  )
}

function MetricStat({ label, value, color }: { label: string; value: string; color: string }) {
  return (
    <View className="w-1/2 pr-3">
      <Text className="text-[11px] text-ivory/65">{label}</Text>
      <Text style={{ color }} className="mt-1 text-3xl font-semibold">
        {value}
      </Text>
    </View>
  )
}

function PillarNote({ title, body }: { title: string; body: string }) {
  return (
    <View>
      <Text className="text-sm font-semibold text-ivory">{title}</Text>
      <Text className="mt-1 text-xs leading-5 text-ivory/70">{body}</Text>
    </View>
  )
}
