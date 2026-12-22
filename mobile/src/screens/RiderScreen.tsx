import React, { useEffect, useMemo, useState } from 'react'
import { Pressable, ScrollView, Text, TextInput, View } from 'react-native'
import { acceptOffer, declineOffer, getRiderOffers, pingRiderLocation } from '../lib/api'
import { formatClock, formatCoord, formatError, shortId } from '../lib/format'
import { CITY_CENTER, SAMPLE_RIDERS_INITIAL } from '../lib/sampleData'
import { useAppStore } from '../lib/store'
import type { RiderOfferItem } from '../lib/types'
import { StatusPill } from '../components/StatusPill'

const STEP_DEG = 0.0022

export function RiderScreen() {
  const { mode, evalActors, selectedRiderId, setSelectedRiderId, setAuthModalOpen, tokenForRider } =
    useAppStore()

  const [lat, setLat] = useState(CITY_CENTER.lat)
  const [lng, setLng] = useState(CITY_CENTER.lng)
  const [speedKmh, setSpeedKmh] = useState(24)
  const [autoPing, setAutoPing] = useState(false)
  const [lastPingAt, setLastPingAt] = useState<string | null>(null)
  const [activeCount, setActiveCount] = useState(0)
  const [offers, setOffers] = useState<RiderOfferItem[]>([])
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [notice, setNotice] = useState<string | null>(null)
  const [nowMs, setNowMs] = useState(Date.now())

  const riders = useMemo(() => {
    const live = evalActors?.riders
    if (live && live.length > 0) {
      return live.map((r, i) => ({
        id: r.id,
        label: `Rider ${i + 1} (${shortId(r.id, 6)})`,
        capacity: r.capacity,
      }))
    }
    return SAMPLE_RIDERS_INITIAL.map((r) => ({ id: r.id, label: r.label, capacity: r.capacity }))
  }, [evalActors])

  useEffect(() => {
    const t = setInterval(() => setNowMs(Date.now()), 1000)
    return () => clearInterval(t)
  }, [])

  async function sendPing(nextLat = lat, nextLng = lng) {
    setError(null)
    if (mode !== 'live') {
      setNotice('Sample mode — spawn the eval sandbox to send real 5s GPS pings.')
      setLastPingAt(new Date().toISOString())
      return
    }
    const token = tokenForRider(selectedRiderId)
    if (!token) {
      setAuthModalOpen(true)
      return
    }
    setBusy(true)
    try {
      const res = await pingRiderLocation(
        selectedRiderId,
        { lat: nextLat, lng: nextLng, speed_kmh: speedKmh },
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
    if (mode !== 'live') return
    const token = tokenForRider(selectedRiderId)
    if (!token) return
    try {
      const res = await getRiderOffers(selectedRiderId, token)
      setOffers(res.data.offers)
    } catch (err) {
      setError(formatError(err))
    }
  }

  useEffect(() => {
    if (!autoPing || mode !== 'live') return
    void sendPing()
    void fetchOffers()
    const id = setInterval(() => {
      void sendPing()
      void fetchOffers()
    }, 5000)
    return () => clearInterval(id)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [autoPing, mode, selectedRiderId])

  function nudge(dLat: number, dLng: number) {
    const nextLat = Number((lat + dLat).toFixed(5))
    const nextLng = Number((lng + dLng).toFixed(5))
    setLat(nextLat)
    setLng(nextLng)
    void sendPing(nextLat, nextLng)
  }

  async function respondOffer(offerId: string, action: 'accept' | 'decline') {
    const token = tokenForRider(selectedRiderId)
    if (!token) {
      setAuthModalOpen(true)
      return
    }
    setBusy(true)
    setError(null)
    try {
      if (action === 'accept') {
        const res = await acceptOffer(selectedRiderId, offerId, token)
        setActiveCount(res.data.active_orders)
        setNotice(`Accepted offer ${shortId(offerId)} — active orders: ${res.data.active_orders}.`)
      } else {
        await declineOffer(selectedRiderId, offerId, token)
        setNotice(`Declined offer ${shortId(offerId)}. Re-enqueued for next rider.`)
      }
      await fetchOffers()
    } catch (err) {
      setError(formatError(err))
    } finally {
      setBusy(false)
    }
  }

  function secondsLeft(expiresIso: string): number {
    return Math.max(0, Math.round((Date.parse(expiresIso) - nowMs) / 1000))
  }

  return (
    <ScrollView className="flex-1 bg-parchment" contentContainerClassName="gap-5 p-4 pb-8">
      {/* Rider Location Console */}
      <View className="rounded-2xl border border-espresso/15 bg-linen p-4">
        <View className="flex-row flex-wrap items-center justify-between gap-2">
          <View className="flex-1">
            <Text className="text-lg font-medium text-espresso">Rider Location Console</Text>
            <Text className="mt-0.5 text-xs text-mineral">
              Stream 5s GPS pings into Redis GEO via 1-RTT Lua. Silent 60s → offline.
            </Text>
          </View>
          <StatusPill tone={autoPing ? 'sage' : 'neutral'} dot>
            {autoPing ? 'Auto 5s' : 'Paused'}
          </StatusPill>
        </View>

        <Text className="mt-4 text-xs font-medium text-mineral">Active rider</Text>
        <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerClassName="mt-1.5 flex-row gap-2">
          {riders.map((r) => (
            <Pressable
              key={r.id}
              onPress={() => {
                setSelectedRiderId(r.id)
                setOffers([])
              }}
              className={`rounded-full border px-3 py-1.5 ${
                selectedRiderId === r.id ? 'border-espresso bg-espresso' : 'border-espresso/20 bg-sand'
              }`}
            >
              <Text
                className={`text-xs font-medium ${
                  selectedRiderId === r.id ? 'text-ivory' : 'text-espresso'
                }`}
              >
                {r.label} (cap {r.capacity})
              </Text>
            </Pressable>
          ))}
        </ScrollView>

        <View className="mt-3 flex-row gap-3">
          <View className="flex-1">
            <Text className="mb-1 text-xs font-medium text-mineral">Latitude</Text>
            <TextInput
              value={String(lat)}
              onChangeText={(v) => setLat(Number.parseFloat(v) || CITY_CENTER.lat)}
              keyboardType="numeric"
              className="rounded-xl border border-espresso/20 bg-linen px-3 py-2 text-sm text-espresso"
            />
          </View>
          <View className="flex-1">
            <Text className="mb-1 text-xs font-medium text-mineral">Longitude</Text>
            <TextInput
              value={String(lng)}
              onChangeText={(v) => setLng(Number.parseFloat(v) || CITY_CENTER.lng)}
              keyboardType="numeric"
              className="rounded-xl border border-espresso/20 bg-linen px-3 py-2 text-sm text-espresso"
            />
          </View>
        </View>

        {/* Speed stepper */}
        <View className="mt-3 flex-row items-center justify-between rounded-xl border border-espresso/10 bg-sand/60 px-3.5 py-2.5">
          <Text className="text-xs font-medium text-espresso">Speed: {speedKmh} km/h</Text>
          <View className="flex-row gap-2">
            <Pressable
              onPress={() => setSpeedKmh((v) => Math.max(5, v - 5))}
              className="h-8 w-8 items-center justify-center rounded-lg border border-espresso/20 bg-linen"
            >
              <Text className="text-base font-semibold text-espresso">-</Text>
            </Pressable>
            <Pressable
              onPress={() => setSpeedKmh((v) => Math.min(55, v + 5))}
              className="h-8 w-8 items-center justify-center rounded-lg border border-espresso/20 bg-linen"
            >
              <Text className="text-base font-semibold text-espresso">+</Text>
            </Pressable>
          </View>
        </View>

        {/* Directional Nudge Pad */}
        <View className="mt-4 rounded-xl border border-espresso/10 bg-sand/60 p-4">
          <View className="flex-row items-center justify-between">
            <Text className="text-xs font-semibold text-espresso">Move rider position</Text>
            <Text className="text-[11px] text-mineral">{formatCoord(lat, lng)}</Text>
          </View>
          <View className="mt-3 self-center">
            <View className="flex-row justify-center">
              <NudgeButton label="North" onPress={() => nudge(STEP_DEG, 0)} />
            </View>
            <View className="mt-2 flex-row gap-2">
              <NudgeButton label="West" onPress={() => nudge(0, -STEP_DEG)} />
              <NudgeButton label="Ping" tone="vermilion" onPress={() => void sendPing()} />
              <NudgeButton label="East" onPress={() => nudge(0, STEP_DEG)} />
            </View>
            <View className="mt-2 flex-row justify-center">
              <NudgeButton label="South" onPress={() => nudge(-STEP_DEG, 0)} />
            </View>
          </View>
        </View>

        <View className="mt-4 flex-row flex-wrap items-center justify-between gap-2 border-t border-espresso/10 pt-4">
          <Text className="text-[11px] text-mineral">
            Active: <Text className="font-semibold text-espresso">{activeCount}</Text> · Last:{' '}
            {lastPingAt ? formatClock(lastPingAt) : '—'}
          </Text>
          <View className="flex-row gap-2">
            <Pressable
              onPress={() => setAutoPing((v) => !v)}
              className={`rounded-xl border px-3.5 py-2.5 ${
                autoPing ? 'border-sage/40 bg-sage/15' : 'border-espresso/20 bg-linen'
              }`}
            >
              <Text className={`text-xs font-semibold ${autoPing ? 'text-sage' : 'text-espresso'}`}>
                {autoPing ? 'Stop 5s Pings' : 'Start 5s Pings'}
              </Text>
            </Pressable>
            <Pressable
              disabled={busy}
              onPress={() => void sendPing()}
              className={`rounded-xl bg-vermilion px-4 py-2.5 ${busy ? 'opacity-60' : ''}`}
            >
              <Text className="text-xs font-semibold text-ivory">Send Ping</Text>
            </Pressable>
          </View>
        </View>

        {error ? (
          <View className="mt-3 rounded-xl border border-tomato/30 bg-tomato/10 p-3">
            <Text className="text-xs text-tomato">{error}</Text>
          </View>
        ) : null}
        {notice ? (
          <View className="mt-3 rounded-xl border border-sage/30 bg-sage/10 p-3">
            <Text className="text-xs text-sage">{notice}</Text>
          </View>
        ) : null}
      </View>

      {/* Dispatch Offers Inbox */}
      <View className="overflow-hidden rounded-2xl border border-espresso/15 bg-linen">
        <View className="flex-row items-center justify-between border-b border-espresso/10 px-4 py-3.5">
          <View className="flex-1 pr-2">
            <Text className="text-sm font-semibold text-espresso">Dispatch Offers</Text>
            <Text className="text-[11px] text-mineral">
              Atomic 30s offer window (zero-DB Redis fast path).
            </Text>
          </View>
          <Pressable
            onPress={() => void fetchOffers()}
            className="rounded-xl border border-espresso/20 bg-sand px-3 py-1.5"
          >
            <Text className="text-xs font-semibold text-espresso">Refresh</Text>
          </Pressable>
        </View>

        {offers.length === 0 ? (
          <View className="p-5">
            <Text className="text-sm font-medium text-espresso">No pending offers for this rider.</Text>
            <Text className="mt-1 text-xs leading-5 text-mineral">
              Keep pings running, place and pay an order, and mark it READY to watch the async Redis Stream worker offer it here.
            </Text>
          </View>
        ) : (
          offers.map((offer) => {
            const left = secondsLeft(offer.expires_at)
            const pct = Math.min(100, (left / 30) * 100)
            return (
              <View key={offer.offer_id} className="gap-3 border-b border-espresso/10 p-4">
                <View className="flex-row items-start justify-between gap-2">
                  <View className="flex-1">
                    <Text className="text-sm font-semibold text-espresso">
                      Order {shortId(offer.order_id, 12)}
                    </Text>
                    <Text className="mt-0.5 text-xs text-mineral">
                      {offer.distance_km.toFixed(2)} km · Surge {offer.surge_multiplier.toFixed(2)}×
                      {offer.is_batched ? ` · Batched (+${offer.route_detour_km.toFixed(2)} km)` : ''}
                    </Text>
                  </View>
                  <StatusPill tone={left <= 8 ? 'tomato' : 'saffron'} dot>
                    {left}s left
                  </StatusPill>
                </View>

                <View className="h-1.5 overflow-hidden rounded-full bg-sand">
                  <View
                    style={{ width: `${pct}%` }}
                    className={`h-full rounded-full ${left <= 8 ? 'bg-tomato' : 'bg-saffron'}`}
                  />
                </View>

                <View className="flex-row gap-2">
                  <Pressable
                    disabled={busy}
                    onPress={() => void respondOffer(offer.offer_id, 'accept')}
                    className="flex-1 items-center rounded-xl bg-sage py-2.5"
                  >
                    <Text className="text-xs font-semibold text-ivory">Accept Offer</Text>
                  </Pressable>
                  <Pressable
                    disabled={busy}
                    onPress={() => void respondOffer(offer.offer_id, 'decline')}
                    className="items-center rounded-xl border border-tomato/35 bg-tomato/10 px-4 py-2.5"
                  >
                    <Text className="text-xs font-semibold text-tomato">Decline</Text>
                  </Pressable>
                </View>
              </View>
            )
          })
        )}
      </View>
    </ScrollView>
  )
}

function NudgeButton({
  label,
  tone = 'neutral',
  onPress,
}: {
  label: string
  tone?: 'neutral' | 'vermilion'
  onPress: () => void
}) {
  return (
    <Pressable
      onPress={onPress}
      className={`h-11 w-16 items-center justify-center rounded-xl border ${
        tone === 'vermilion'
          ? 'border-tomato/35 bg-tomato/15'
          : 'border-espresso/20 bg-linen'
      }`}
    >
      <Text
        className={`text-xs font-semibold ${
          tone === 'vermilion' ? 'text-tomato' : 'text-espresso'
        }`}
      >
        {label}
      </Text>
    </Pressable>
  )
}
