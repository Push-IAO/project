import * as Clipboard from 'expo-clipboard'
import React, { useMemo, useState } from 'react'
import { Pressable, ScrollView, Text, TextInput, View } from 'react-native'
import { API_BASE_URL, createOrder } from '../lib/api'
import {
  formatError,
  formatEta,
  formatMoney,
  randomIdempotencyKey,
  shortId,
  statusLabel,
} from '../lib/format'
import { SAMPLE_RESTAURANTS } from '../lib/sampleData'
import { useAppStore } from '../lib/store'
import type { OrderItemRequest } from '../lib/types'
import { IconCopy, IconRefresh } from '../components/Icons'
import { StatusPill } from '../components/StatusPill'

export function OrdersScreen() {
  const {
    mode,
    session,
    evalActors,
    activeOrders,
    setActiveTab,
    setAuthModalOpen,
    setSelectedOrderId,
    upsertLiveOrder,
  } = useAppStore()

  const restaurants = useMemo(() => {
    const liveRests = evalActors?.restaurants
    if (liveRests && liveRests.length > 0) {
      return liveRests.map((r, i) => ({ id: r.id, name: `Kitchen ${i + 1} (${shortId(r.id, 6)})` }))
    }
    return SAMPLE_RESTAURANTS.map((r) => ({ id: r.id, name: r.name }))
  }, [evalActors])

  const [restaurantId, setRestaurantId] = useState(restaurants[0]?.id ?? '')
  const [dropoffLat, setDropoffLat] = useState('12.9792')
  const [dropoffLng, setDropoffLng] = useState('77.6054')
  const [idempotencyKey, setIdempotencyKey] = useState(randomIdempotencyKey('app'))
  const [items, setItems] = useState<OrderItemRequest[]>([
    { name: 'Malabar Parotta Set', quantity: 2, unit_price: 9.5 },
    { name: 'Cardamom Lassi', quantity: 1, unit_price: 4.5 },
  ])
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [resultNote, setResultNote] = useState<string | null>(null)
  const [lastOrder, setLastOrder] = useState<{ id: string; total: number } | null>(null)
  const [copied, setCopied] = useState(false)

  const orderTotal = useMemo(
    () => items.reduce((sum, item) => sum + item.quantity * item.unit_price, 0),
    [items],
  )

  const customerToken =
    session?.role === 'CUSTOMER' || session?.role === 'ADMIN'
      ? session.token
      : evalActors?.customers[0]?.token ?? null

  function updateItem(idx: number, patch: Partial<OrderItemRequest>) {
    setItems((prev) => prev.map((it, i) => (i === idx ? { ...it, ...patch } : it)))
  }

  async function submitOrder(reuseKey: boolean) {
    setError(null)
    setResultNote(null)

    if (!customerToken || mode !== 'live') {
      setAuthModalOpen(true)
      return
    }

    const activeRestId = restaurants.some((r) => r.id === restaurantId)
      ? restaurantId
      : restaurants[0]?.id
    if (!activeRestId) {
      setError('Spawn eval actors or select a valid restaurant UUID first.')
      return
    }

    const key = reuseKey ? idempotencyKey : randomIdempotencyKey('app')
    if (!reuseKey) setIdempotencyKey(key)

    setBusy(true)
    try {
      const { order, replayed, status, elapsedMs } = await createOrder(
        {
          restaurant_id: activeRestId,
          dropoff_lat: Number.parseFloat(dropoffLat) || 12.9792,
          dropoff_lng: Number.parseFloat(dropoffLng) || 77.6054,
          items: items.filter((it) => it.name.trim().length > 0 && it.quantity >= 1),
        },
        key,
        customerToken,
      )
      upsertLiveOrder(order)
      setLastOrder({ id: order.id, total: order.total })
      setResultNote(
        replayed
          ? `HTTP ${status} (${elapsedMs} ms) — Idempotency-Replayed: true. Returned original order ${shortId(order.id)}.`
          : `HTTP ${status} (${elapsedMs} ms) — Created order ${shortId(order.id)} (${formatMoney(order.total)}).`,
      )
    } catch (err) {
      setError(formatError(err))
    } finally {
      setBusy(false)
    }
  }

  const webhookSnippet = useMemo(() => {
    const o =
      lastOrder ??
      (activeOrders[0] ? { id: activeOrders[0].id, total: activeOrders[0].total } : null)
    const id = o?.id ?? '<order_id>'
    const total = o ? o.total.toFixed(2) : '23.50'
    return `# Sign externally with PAYMENT_WEBHOOK_SECRET (never bundled in app)
TS=$(date +%s)
BODY='{"id":"evt_${id.slice(0, 8)}","type":"payment.succeeded","data":{"order_id":"${id}","amount":${total}}}'
SIG=$(printf '%s.%s' "$TS" "$BODY" | openssl dgst -sha256 -hmac "$PAYMENT_WEBHOOK_SECRET" -hex | awk '{print $2}')
curl -X POST "${API_BASE_URL}/api/payments/webhook" \\
  -H "Content-Type: application/json" \\
  -H "X-Signature: t=$TS,v1=$SIG" \\
  -d "$BODY"`
  }, [lastOrder, activeOrders])

  async function copyWebhook() {
    await Clipboard.setStringAsync(webhookSnippet)
    setCopied(true)
    setTimeout(() => setCopied(false), 1800)
  }

  return (
    <ScrollView className="flex-1 bg-parchment" contentContainerClassName="gap-5 p-4 pb-8">
      {/* Create Order Card */}
      <View className="rounded-2xl border border-espresso/15 bg-linen p-4">
        <View className="flex-row flex-wrap items-center justify-between gap-2">
          <View className="flex-1">
            <Text className="text-lg font-medium text-espresso">Create Idempotent Order</Text>
            <Text className="mt-0.5 text-xs text-mineral">
              Every request sends an explicit Idempotency-Key. Replay it to verify zero duplicate rows.
            </Text>
          </View>
          <StatusPill tone={mode === 'live' ? 'sage' : 'saffron'} dot>
            {mode === 'live' ? 'Live API' : 'Sandbox required'}
          </StatusPill>
        </View>

        {/* Restaurant chips */}
        <Text className="mt-4 text-xs font-medium text-mineral">Restaurant</Text>
        <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerClassName="mt-1.5 flex-row gap-2">
          {restaurants.map((rest) => {
            const active = (restaurants.some((r) => r.id === restaurantId) ? restaurantId : restaurants[0]?.id) === rest.id
            return (
              <Pressable
                key={rest.id}
                onPress={() => setRestaurantId(rest.id)}
                className={`rounded-full border px-3 py-1.5 ${
                  active ? 'border-espresso bg-espresso' : 'border-espresso/20 bg-sand'
                }`}
              >
                <Text className={`text-xs font-medium ${active ? 'text-ivory' : 'text-espresso'}`}>
                  {rest.name}
                </Text>
              </Pressable>
            )
          })}
        </ScrollView>

        <View className="mt-3 flex-row gap-3">
          <View className="flex-1">
            <Text className="mb-1 text-xs font-medium text-mineral">Dropoff lat</Text>
            <TextInput
              value={dropoffLat}
              onChangeText={setDropoffLat}
              keyboardType="numeric"
              className="rounded-xl border border-espresso/20 bg-linen px-3 py-2 text-sm text-espresso"
            />
          </View>
          <View className="flex-1">
            <Text className="mb-1 text-xs font-medium text-mineral">Dropoff lng</Text>
            <TextInput
              value={dropoffLng}
              onChangeText={setDropoffLng}
              keyboardType="numeric"
              className="rounded-xl border border-espresso/20 bg-linen px-3 py-2 text-sm text-espresso"
            />
          </View>
        </View>

        {/* Order items */}
        <View className="mt-4 gap-2">
          <View className="flex-row items-center justify-between">
            <Text className="text-xs font-medium text-mineral">Order items</Text>
            <Pressable
              onPress={() =>
                setItems((prev) => [...prev, { name: 'Spice Chai', quantity: 1, unit_price: 3.5 }])
              }
            >
              <Text className="text-xs font-semibold text-tomato">+ Add item</Text>
            </Pressable>
          </View>

          {items.map((item, idx) => (
            <View key={`item-${idx}`} className="flex-row gap-2">
              <TextInput
                value={item.name}
                onChangeText={(name) => updateItem(idx, { name })}
                className="flex-1 rounded-xl border border-espresso/20 bg-linen px-3 py-2 text-sm text-espresso"
              />
              <TextInput
                value={String(item.quantity)}
                onChangeText={(v) => updateItem(idx, { quantity: Math.max(1, Number.parseInt(v, 10) || 1) })}
                keyboardType="number-pad"
                className="w-12 rounded-xl border border-espresso/20 bg-linen px-2 py-2 text-center text-sm text-espresso"
              />
              <TextInput
                value={String(item.unit_price)}
                onChangeText={(v) => updateItem(idx, { unit_price: Math.max(0, Number.parseFloat(v) || 0) })}
                keyboardType="numeric"
                className="w-16 rounded-xl border border-espresso/20 bg-linen px-2 py-2 text-center text-sm text-espresso"
              />
            </View>
          ))}
        </View>

        {/* Idempotency Key */}
        <Text className="mt-4 mb-1 text-xs font-medium text-mineral">Idempotency-Key</Text>
        <View className="flex-row items-center gap-2">
          <TextInput
            value={idempotencyKey}
            onChangeText={setIdempotencyKey}
            autoCapitalize="none"
            className="flex-1 rounded-xl border border-espresso/20 bg-linen px-3 py-2 text-sm text-espresso"
          />
          <Pressable
            onPress={() => setIdempotencyKey(randomIdempotencyKey('app'))}
            className="h-10 w-10 items-center justify-center rounded-xl border border-espresso/20 bg-sand"
          >
            <IconRefresh size={16} color="#171412" />
          </Pressable>
        </View>

        <View className="mt-4 flex-row flex-wrap items-center justify-between gap-3 border-t border-espresso/10 pt-4">
          <View>
            <Text className="text-[11px] text-mineral">Computed total</Text>
            <Text className="text-lg font-semibold text-espresso">{formatMoney(orderTotal)}</Text>
          </View>
          <View className="flex-row gap-2">
            <Pressable
              disabled={busy}
              onPress={() => void submitOrder(true)}
              className="rounded-xl border border-espresso/20 bg-linen px-3.5 py-2.5"
            >
              <Text className="text-xs font-semibold text-espresso">Replay Key</Text>
            </Pressable>
            <Pressable
              disabled={busy}
              onPress={() => void submitOrder(false)}
              className={`rounded-xl bg-vermilion px-4 py-2.5 ${busy ? 'opacity-60' : ''}`}
            >
              <Text className="text-xs font-semibold text-ivory">
                {busy ? 'Sending…' : 'Place Order'}
              </Text>
            </Pressable>
          </View>
        </View>

        {error ? (
          <View className="mt-3 rounded-xl border border-tomato/30 bg-tomato/10 p-3">
            <Text className="text-xs text-tomato">{error}</Text>
          </View>
        ) : null}
        {resultNote ? (
          <View className="mt-3 rounded-xl border border-sage/30 bg-sage/10 p-3">
            <Text className="text-xs text-sage">{resultNote}</Text>
          </View>
        ) : null}
      </View>

      {/* Orders List */}
      <View className="overflow-hidden rounded-2xl border border-espresso/15 bg-linen">
        <View className="flex-row items-center justify-between border-b border-espresso/10 px-4 py-3">
          <Text className="text-sm font-semibold text-espresso">
            {mode === 'live' ? 'Your Live Orders' : 'Sample Orders'}
          </Text>
          <Text className="text-xs text-mineral">{activeOrders.length} orders</Text>
        </View>

        {activeOrders.length === 0 ? (
          <Text className="p-5 text-sm text-mineral">
            No live orders placed yet. Submit the form above to track one on the map.
          </Text>
        ) : (
          activeOrders.map((order) => (
            <Pressable
              key={order.id}
              onPress={() => {
                setSelectedOrderId(order.id)
                setActiveTab('dispatch')
              }}
              className="flex-row flex-wrap items-center justify-between gap-2 border-b border-espresso/10 px-4 py-3.5"
            >
              <View className="flex-1">
                <View className="flex-row items-center gap-2">
                  <Text className="text-sm font-semibold text-espresso">
                    {shortId(order.id, 12)}
                  </Text>
                  {order.batch_group_id ? (
                    <View className="rounded bg-saffron/15 px-1.5 py-0.5">
                      <Text className="text-[10px] font-semibold text-saffron">Batched</Text>
                    </View>
                  ) : null}
                </View>
                <Text className="mt-0.5 text-xs text-mineral">
                  {formatMoney(order.total)} · {order.payment_status} · ETA {formatEta(order.eta_seconds)}
                </Text>
              </View>
              <StatusPill
                tone={
                  order.status === 'DELIVERED'
                    ? 'sage'
                    : order.status === 'CANCELLED'
                      ? 'tomato'
                      : 'neutral'
                }
              >
                {statusLabel(order.status)}
              </StatusPill>
            </Pressable>
          ))
        )}
      </View>

      {/* Signed Webhook Snippet */}
      <View className="rounded-2xl border border-espresso/15 bg-linen p-4">
        <View className="flex-row items-center justify-between gap-2">
          <View className="flex-1">
            <Text className="text-sm font-semibold text-espresso">Signed Payment Webhook</Text>
            <Text className="mt-0.5 text-xs text-mineral">
              Webhook secrets never ship inside the mobile app. Sign externally to auto-accept PLACED → ACCEPTED.
            </Text>
          </View>
          <Pressable
            onPress={() => void copyWebhook()}
            className="flex-row items-center gap-1.5 rounded-xl border border-espresso/20 bg-sand px-3 py-2"
          >
            <IconCopy size={14} color="#171412" />
            <Text className="text-xs font-semibold text-espresso">{copied ? 'Copied' : 'Copy'}</Text>
          </Pressable>
        </View>
        <ScrollView horizontal className="mt-3 rounded-xl bg-basalt p-3.5">
          <Text className="font-mono text-[11px] leading-5 text-ivory">{webhookSnippet}</Text>
        </ScrollView>
      </View>
    </ScrollView>
  )
}
