import React, { useMemo, useState } from 'react'
import { Pressable, ScrollView, Text, TextInput, View } from 'react-native'
import { getDelays, getSurge } from '../lib/api'
import { delayLabel, formatClock, formatError, shortId } from '../lib/format'
import { CITY_CENTER, SAMPLE_DELAYS, SAMPLE_SURGE_ZONES } from '../lib/sampleData'
import { useAppStore } from '../lib/store'
import type { DelayClassificationResponse, SurgeSnapshotResponse } from '../lib/types'
import { StatusPill } from '../components/StatusPill'

export function OpsScreen() {
  const { mode, session, setAuthModalOpen } = useAppStore()
  const [lat, setLat] = useState(String(CITY_CENTER.lat))
  const [lng, setLng] = useState(String(CITY_CENTER.lng))
  const [surge, setSurge] = useState<SurgeSnapshotResponse | null>(null)
  const [delays, setDelays] = useState<DelayClassificationResponse[]>(SAMPLE_DELAYS)
  const [reasonFilter, setReasonFilter] = useState('ALL')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  const isAdminLive = mode === 'live' && session?.role === 'ADMIN'

  const filteredDelays = useMemo(
    () => (reasonFilter === 'ALL' ? delays : delays.filter((d) => d.reason_code === reasonFilter)),
    [delays, reasonFilter],
  )

  const uniqueReasons = useMemo(
    () => ['ALL', ...Array.from(new Set(delays.map((d) => d.reason_code)))],
    [delays],
  )

  async function probeSurge() {
    setError(null)
    if (!isAdminLive) {
      setError('Admin JWT required for GET /api/ops/surge. Sign in as ADMIN to query live Redis cells.')
      return
    }
    setBusy(true)
    try {
      const res = await getSurge(
        Number.parseFloat(lat) || CITY_CENTER.lat,
        Number.parseFloat(lng) || CITY_CENTER.lng,
        session!.token,
      )
      setSurge(res.data)
    } catch (err) {
      setError(formatError(err))
    } finally {
      setBusy(false)
    }
  }

  async function loadDelays() {
    setError(null)
    if (!isAdminLive) {
      setError('Admin JWT required for GET /api/support/delays. Showing labeled sample classifications.')
      return
    }
    setBusy(true)
    try {
      const res = await getDelays(session!.token, 50)
      setDelays(res.data)
    } catch (err) {
      setError(formatError(err))
    } finally {
      setBusy(false)
    }
  }

  return (
    <ScrollView className="flex-1 bg-parchment" contentContainerClassName="gap-5 p-4 pb-8">
      <View className="flex-row flex-wrap items-center justify-between gap-2">
        <View className="flex-1">
          <Text className="text-xl font-medium text-espresso">Ops, Surge &amp; Delay Audit</Text>
          <Text className="mt-0.5 text-xs text-mineral">
            Live geo-cell surge multipliers and deterministic delay classifications.
          </Text>
        </View>
        <StatusPill tone={isAdminLive ? 'sage' : 'saffron'} dot>
          {isAdminLive ? 'Admin live' : 'Sample preview'}
        </StatusPill>
      </View>

      {!isAdminLive ? (
        <Pressable
          onPress={() => setAuthModalOpen(true)}
          className="self-start rounded-xl border border-espresso/20 bg-linen px-3.5 py-2"
        >
          <Text className="text-xs font-semibold text-espresso">Sign in as Admin</Text>
        </Pressable>
      ) : null}

      {error ? (
        <View className="rounded-xl border border-saffron/35 bg-saffron/15 px-3.5 py-2.5">
          <Text className="text-xs text-espresso">{error}</Text>
        </View>
      ) : null}

      {/* Surge Probe */}
      <View className="rounded-2xl border border-espresso/15 bg-linen p-4">
        <View className="flex-row gap-3">
          <View className="flex-1">
            <Text className="mb-1 text-xs font-medium text-mineral">Zone lat</Text>
            <TextInput
              value={lat}
              onChangeText={setLat}
              keyboardType="numeric"
              className="rounded-xl border border-espresso/20 bg-linen px-3 py-2 text-sm text-espresso"
            />
          </View>
          <View className="flex-1">
            <Text className="mb-1 text-xs font-medium text-mineral">Zone lng</Text>
            <TextInput
              value={lng}
              onChangeText={setLng}
              keyboardType="numeric"
              className="rounded-xl border border-espresso/20 bg-linen px-3 py-2 text-sm text-espresso"
            />
          </View>
        </View>

        <Pressable
          disabled={busy}
          onPress={() => void probeSurge()}
          className={`mt-3 items-center rounded-xl bg-basalt py-3 ${busy ? 'opacity-60' : ''}`}
        >
          <Text className="text-xs font-semibold text-ivory">Probe Surge Zone</Text>
        </Pressable>

        {surge ? (
          <View className="mt-4 flex-row flex-wrap gap-y-3 rounded-xl border border-espresso/10 bg-sand/70 p-3.5">
            <View className="w-1/2">
              <Text className="text-[11px] text-mineral">Cell key</Text>
              <Text className="text-base font-semibold text-espresso">{surge.cell_key}</Text>
            </View>
            <View className="w-1/2">
              <Text className="text-[11px] text-mineral">Surge multiplier</Text>
              <Text className="text-base font-semibold text-tomato">
                {surge.surge_multiplier.toFixed(2)}×
              </Text>
            </View>
            <View className="w-1/2">
              <Text className="text-[11px] text-mineral">Ready demand</Text>
              <Text className="text-base font-semibold text-espresso">{surge.ready_demand}</Text>
            </View>
            <View className="w-1/2">
              <Text className="text-[11px] text-mineral">Available riders</Text>
              <Text className="text-base font-semibold text-espresso">{surge.available_riders}</Text>
            </View>
          </View>
        ) : (
          <View className="mt-4 gap-3">
            {SAMPLE_SURGE_ZONES.map((zone) => (
              <View key={zone.cell_key} className="rounded-xl border border-espresso/10 bg-sand/60 p-3.5">
                <View className="flex-row items-center justify-between">
                  <Text className="text-xs font-semibold text-mineral">Cell {zone.cell_key}</Text>
                  <StatusPill
                    tone={zone.multiplier >= 1.5 ? 'tomato' : zone.multiplier >= 1.25 ? 'saffron' : 'sage'}
                  >
                    {zone.multiplier.toFixed(2)}×
                  </StatusPill>
                </View>
                <View className="mt-2 flex-row justify-between">
                  <Text className="text-xs text-mineral">{zone.demand} ready orders</Text>
                  <Text className="text-xs text-mineral">{zone.riders} riders</Text>
                </View>
                <View className="mt-2 h-1.5 overflow-hidden rounded-full bg-sand-strong">
                  <View
                    style={{ width: `${Math.min(100, (zone.demand / Math.max(1, zone.riders)) * 30)}%` }}
                    className={`h-full rounded-full ${
                      zone.multiplier >= 1.5
                        ? 'bg-tomato'
                        : zone.multiplier >= 1.25
                          ? 'bg-saffron'
                          : 'bg-sage'
                    }`}
                  />
                </View>
              </View>
            ))}
          </View>
        )}
      </View>

      {/* Delay Classifications */}
      <View className="overflow-hidden rounded-2xl border border-espresso/15 bg-linen">
        <View className="gap-2.5 border-b border-espresso/10 p-4">
          <View className="flex-row items-center justify-between">
            <Text className="text-sm font-semibold text-espresso">
              Classified Delays ({filteredDelays.length}/{delays.length})
            </Text>
            <Pressable
              onPress={() => void loadDelays()}
              className="rounded-xl border border-espresso/20 bg-sand px-3 py-1.5"
            >
              <Text className="text-xs font-semibold text-espresso">Refresh</Text>
            </Pressable>
          </View>

          <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerClassName="flex-row gap-1.5">
            {uniqueReasons.map((r) => (
              <Pressable
                key={r}
                onPress={() => setReasonFilter(r)}
                className={`rounded-full border px-2.5 py-1 ${
                  reasonFilter === r ? 'border-espresso bg-espresso' : 'border-espresso/15 bg-sand'
                }`}
              >
                <Text
                  className={`text-[11px] font-medium ${
                    reasonFilter === r ? 'text-ivory' : 'text-espresso'
                  }`}
                >
                  {r === 'ALL' ? 'All reasons' : delayLabel(r)}
                </Text>
              </Pressable>
            ))}
          </ScrollView>
        </View>

        {filteredDelays.map((row) => (
          <View key={`${row.order_id}-${row.classified_at}`} className="gap-1.5 border-b border-espresso/10 p-4">
            <View className="flex-row items-center justify-between gap-2">
              <Text className="text-xs font-semibold text-espresso">{shortId(row.order_id, 10)}</Text>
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
            </View>
            <Text className="text-xs leading-5 text-mineral">{row.explanation}</Text>
            <Text className="text-[11px] text-mineral-soft">
              {row.minutes_delayed.toFixed(1)} min delay · {formatClock(row.classified_at)}
            </Text>
          </View>
        ))}
      </View>
    </ScrollView>
  )
}
