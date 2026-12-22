import React, { useEffect, useState } from 'react'
import { Pressable, Text, TextInput, View } from 'react-native'
import {
  askSupport,
  connectOrderStream,
  updateOrderStatus,
  type SseConnectionState,
} from '../lib/api'
import {
  ORDER_STEPS,
  formatClock,
  formatError,
  formatEta,
  formatMoney,
  shortId,
  statusLabel,
} from '../lib/format'
import { useAppStore } from '../lib/store'
import type { OrderResponse, OrderStatus, SupportAskResponse } from '../lib/types'
import { IconSend } from './Icons'
import { StatusPill, type PillTone } from './StatusPill'

interface OrderInspectorProps {
  order: OrderResponse | null
  onOpenAuth: () => void
}

function stepTone(status: OrderStatus): PillTone {
  switch (status) {
    case 'DELIVERED':
      return 'sage'
    case 'CANCELLED':
      return 'tomato'
    case 'READY':
    case 'PICKED_UP':
      return 'saffron'
    default:
      return 'neutral'
  }
}

function sseBadge(state: SseConnectionState, isSample: boolean): { label: string; tone: PillTone } {
  if (isSample) return { label: 'Simulated feed', tone: 'saffron' }
  switch (state) {
    case 'open':
      return { label: 'SSE live', tone: 'sage' }
    case 'polling':
      return { label: 'Live 3s poll', tone: 'sage' }
    case 'connecting':
    case 'reconnecting':
      return { label: 'Connecting', tone: 'saffron' }
    case 'closed':
      return { label: 'Stream closed', tone: 'neutral' }
    case 'error':
      return { label: 'Stream error', tone: 'tomato' }
    default:
      return { label: 'Idle', tone: 'neutral' }
  }
}

export function OrderInspector({ order, onOpenAuth }: OrderInspectorProps) {
  const {
    mode,
    tokenForOrderAccess,
    tokenForRestaurant,
    tokenForRider,
    upsertLiveOrder,
    applyTrackingEvent,
  } = useAppStore()

  const [sseState, setSseState] = useState<SseConnectionState>('idle')
  const [lastEventTime, setLastEventTime] = useState<string | null>(null)
  const [actionBusy, setActionBusy] = useState(false)
  const [actionError, setActionError] = useState<string | null>(null)

  const [question, setQuestion] = useState('Where is my order?')
  const [aiBusy, setAiBusy] = useState(false)
  const [aiError, setAiError] = useState<string | null>(null)
  const [aiReply, setAiReply] = useState<SupportAskResponse | null>(null)

  const orderId = order?.id ?? null
  const orderStatus = order?.status ?? null

  useEffect(() => {
    setAiReply(null)
    setAiError(null)
    setActionError(null)

    if (!orderId || mode !== 'live' || orderStatus === 'DELIVERED' || orderStatus === 'CANCELLED') {
      setSseState(orderId && mode === 'live' ? 'closed' : 'idle')
      return
    }

    const token = tokenForOrderAccess()
    if (!token) {
      setSseState('idle')
      return
    }

    return connectOrderStream(
      orderId,
      token,
      (ev) => {
        setLastEventTime(ev.timestamp)
        applyTrackingEvent(ev)
      },
      setSseState,
    )
  }, [orderId, orderStatus, mode, tokenForOrderAccess, applyTrackingEvent])

  async function transitionTo(nextStatus: OrderStatus) {
    if (!order) return
    if (mode !== 'live') {
      setActionError('Spawn the eval sandbox or sign in to mutate live orders.')
      return
    }
    const token =
      nextStatus === 'PICKED_UP' || nextStatus === 'DELIVERED'
        ? tokenForRider(order.rider_id)
        : nextStatus === 'CANCELLED'
          ? tokenForOrderAccess()
          : tokenForRestaurant(order.restaurant_id)

    if (!token) {
      onOpenAuth()
      return
    }

    setActionBusy(true)
    setActionError(null)
    try {
      const res = await updateOrderStatus(order.id, nextStatus, token)
      upsertLiveOrder(res.data)
    } catch (err) {
      setActionError(formatError(err))
    } finally {
      setActionBusy(false)
    }
  }

  async function handleAsk(prompt?: string) {
    const q = (prompt ?? question).trim()
    if (!order || !q) return
    setQuestion(q)
    setAiError(null)

    if (mode !== 'live') {
      setAiReply({
        order_id: order.id,
        answer: `Sample preview: order ${shortId(order.id)} is ${order.status} (${order.payment_status}) with an estimated arrival of ${formatEta(order.eta_seconds)}. Spawn the eval sandbox to query the live Gemini + tool pipeline.`,
        status: order.status,
        payment_status: order.payment_status,
        eta_seconds: order.eta_seconds,
        eta_at: order.eta_at,
        delay_reason: 'ON_TIME',
        delay_explanation: 'Sample reading — no delay threshold exceeded.',
        tools_used: ['getOrderStatus', 'getLiveLocationAndEta'],
        ai_fallback: true,
      })
      return
    }

    const token = tokenForOrderAccess()
    if (!token) {
      onOpenAuth()
      return
    }

    setAiBusy(true)
    try {
      const res = await askSupport(order.id, q, token)
      setAiReply(res.data)
    } catch (err) {
      setAiError(formatError(err))
    } finally {
      setAiBusy(false)
    }
  }

  const streamMeta = sseBadge(sseState, mode === 'sample')
  const stepIdx = !order || order.status === 'CANCELLED' ? -1 : ORDER_STEPS.indexOf(order.status)

  return (
    <View className="overflow-hidden rounded-2xl border border-espresso/15 bg-linen">
      {/* Header */}
      <View className="flex-row flex-wrap items-center justify-between gap-2 border-b border-espresso/10 px-4 py-3">
        <View className="flex-row items-center gap-2">
          <Text className="text-sm font-semibold text-espresso">Order Inspector</Text>
          {order ? (
            <StatusPill tone={stepTone(order.status)}>{statusLabel(order.status)}</StatusPill>
          ) : null}
        </View>
        <StatusPill tone={streamMeta.tone} dot>
          {streamMeta.label}
        </StatusPill>
      </View>

      {!order ? (
        <View className="items-start gap-3 p-5">
          <Text className="text-sm leading-5 text-mineral">
            Select an order on the map or place a live order to inspect its tracking stream, ETA, and AI support.
          </Text>
          <Pressable onPress={onOpenAuth} className="rounded-xl bg-vermilion px-4 py-2.5">
            <Text className="text-sm font-semibold text-ivory">Spawn Eval Sandbox</Text>
          </Pressable>
        </View>
      ) : (
        <View className="gap-4 p-4">
          {/* Key readout row */}
          <View className="flex-row gap-3 rounded-xl border border-espresso/10 bg-sand/70 p-3.5">
            <View className="flex-1">
              <Text className="text-[11px] text-mineral">Order ID</Text>
              <Text className="mt-0.5 text-sm font-semibold text-espresso">{shortId(order.id)}</Text>
            </View>
            <View className="flex-1">
              <Text className="text-[11px] text-mineral">Live ETA</Text>
              <Text className="mt-0.5 text-sm font-semibold text-tomato">
                {formatEta(order.eta_seconds)}
              </Text>
            </View>
            <View className="flex-1">
              <Text className="text-[11px] text-mineral">Total</Text>
              <Text className="mt-0.5 text-sm font-semibold text-espresso">
                {formatMoney(order.total)}
              </Text>
            </View>
          </View>

          {/* 5-step Lifecycle Rail */}
          <View>
            <View className="mb-2 flex-row items-center justify-between">
              <Text className="text-[11px] text-mineral">Lifecycle</Text>
              <Text className="text-[11px] text-mineral">
                Payment: <Text className="font-semibold text-espresso">{order.payment_status}</Text>
              </Text>
            </View>
            <View className="flex-row gap-1.5">
              {ORDER_STEPS.map((step, idx) => {
                const reached = stepIdx >= idx
                const isCurrent = order.status === step
                return (
                  <View key={step} className="flex-1 gap-1.5">
                    <View
                      className={`h-1.5 rounded-full ${
                        isCurrent ? 'bg-tomato' : reached ? 'bg-sage' : 'bg-sand-strong'
                      }`}
                    />
                    <Text
                      numberOfLines={1}
                      className={`text-[10px] ${
                        isCurrent ? 'font-semibold text-espresso' : 'text-mineral'
                      }`}
                    >
                      {statusLabel(step)}
                    </Text>
                  </View>
                )
              })}
            </View>
          </View>

          {/* Metadata Grid */}
          <View className="flex-row flex-wrap gap-y-2.5 border-y border-espresso/10 py-3">
            <View className="w-1/2 pr-2">
              <Text className="text-[11px] text-mineral">Assigned rider</Text>
              <Text className="mt-0.5 text-xs font-semibold text-espresso">
                {order.rider_id ? shortId(order.rider_id) : 'Awaiting dispatch'}
              </Text>
            </View>
            <View className="w-1/2 pl-2">
              <Text className="text-[11px] text-mineral">Surge</Text>
              <Text className="mt-0.5 text-xs font-semibold text-espresso">
                {(order.surge_multiplier ?? 1).toFixed(2)}×
              </Text>
            </View>
            <View className="w-1/2 pr-2">
              <Text className="text-[11px] text-mineral">Route batch</Text>
              <Text className="mt-0.5 text-xs font-semibold text-espresso">
                {order.batch_group_id ? shortId(order.batch_group_id) : 'Solo leg'}
              </Text>
            </View>
            <View className="w-1/2 pl-2">
              <Text className="text-[11px] text-mineral">Last event</Text>
              <Text className="mt-0.5 text-xs font-semibold text-espresso">
                {lastEventTime ? formatClock(lastEventTime) : formatClock(order.updated_at)}
              </Text>
            </View>
          </View>

          {/* Legal Status Transitions */}
          <View className="flex-row flex-wrap gap-2">
            {order.status === 'PLACED' ? (
              <ActionChip
                label="Mark Accepted"
                disabled={actionBusy}
                onPress={() => void transitionTo('ACCEPTED')}
              />
            ) : null}
            {order.status === 'ACCEPTED' ? (
              <ActionChip
                label="Mark Ready"
                tone="saffron"
                disabled={actionBusy}
                onPress={() => void transitionTo('READY')}
              />
            ) : null}
            {order.status === 'READY' && order.rider_id ? (
              <ActionChip
                label="Mark Picked Up"
                disabled={actionBusy}
                onPress={() => void transitionTo('PICKED_UP')}
              />
            ) : null}
            {order.status === 'PICKED_UP' ? (
              <ActionChip
                label="Mark Delivered"
                tone="sage"
                disabled={actionBusy}
                onPress={() => void transitionTo('DELIVERED')}
              />
            ) : null}
            {order.status === 'PLACED' || order.status === 'ACCEPTED' || order.status === 'READY' ? (
              <ActionChip
                label="Cancel Order"
                tone="tomato"
                disabled={actionBusy}
                onPress={() => void transitionTo('CANCELLED')}
              />
            ) : null}
          </View>

          {actionError ? (
            <View className="rounded-lg border border-tomato/30 bg-tomato/10 px-3 py-2">
              <Text className="text-xs text-tomato">{actionError}</Text>
            </View>
          ) : null}

          {/* Tool-grounded AI Order Support */}
          <View className="gap-2.5 border-t border-espresso/10 pt-4">
            <View className="flex-row items-center justify-between">
              <Text className="text-xs font-semibold text-espresso">AI Order Support</Text>
              <Text className="text-[11px] text-mineral">Grounded in real tools</Text>
            </View>

            <View className="flex-row flex-wrap gap-1.5">
              <Pressable
                onPress={() => void handleAsk('Where is my order?')}
                className="rounded-full border border-espresso/15 bg-sand px-3 py-1.5"
              >
                <Text className="text-[11px] font-medium text-espresso">Where is my order?</Text>
              </Pressable>
              <Pressable
                onPress={() => void handleAsk('Why is it late?')}
                className="rounded-full border border-espresso/15 bg-sand px-3 py-1.5"
              >
                <Text className="text-[11px] font-medium text-espresso">Why is it late?</Text>
              </Pressable>
            </View>

            <View className="flex-row items-center gap-2">
              <TextInput
                value={question}
                onChangeText={setQuestion}
                placeholder="Ask about status, ETA, or delay..."
                placeholderTextColor="#706860"
                returnKeyType="send"
                onSubmitEditing={() => void handleAsk()}
                className="flex-1 rounded-xl border border-espresso/20 bg-linen px-3 py-2.5 text-sm text-espresso"
              />
              <Pressable
                disabled={aiBusy}
                onPress={() => void handleAsk()}
                className={`h-11 w-11 items-center justify-center rounded-xl bg-espresso ${
                  aiBusy ? 'opacity-50' : ''
                }`}
              >
                <IconSend size={17} color="#faf6ef" />
              </Pressable>
            </View>

            {aiError ? (
              <View className="rounded-lg border border-tomato/30 bg-tomato/10 px-3 py-2">
                <Text className="text-xs text-tomato">{aiError}</Text>
              </View>
            ) : null}

            {aiReply ? (
              <View className="rounded-xl border border-espresso/10 bg-sand/60 p-3">
                <Text className="text-xs leading-5 text-espresso">{aiReply.answer}</Text>
                <View className="mt-2 flex-row flex-wrap items-center gap-1.5">
                  {aiReply.tools_used.map((tool) => (
                    <View
                      key={tool}
                      className="rounded border border-espresso/15 bg-linen px-1.5 py-0.5"
                    >
                      <Text className="text-[10px] font-medium text-espresso">{tool}</Text>
                    </View>
                  ))}
                  {aiReply.ai_fallback ? (
                    <Text className="text-[10px] font-semibold text-saffron">
                      Deterministic fallback
                    </Text>
                  ) : null}
                </View>
              </View>
            ) : null}
          </View>
        </View>
      )}
    </View>
  )
}

function ActionChip({
  label,
  tone = 'neutral',
  disabled,
  onPress,
}: {
  label: string
  tone?: 'neutral' | 'saffron' | 'sage' | 'tomato'
  disabled: boolean
  onPress: () => void
}) {
  const styles = {
    neutral: 'border-espresso/20 bg-linen text-espresso',
    saffron: 'border-saffron/40 bg-saffron/15 text-saffron',
    sage: 'border-sage/40 bg-sage/15 text-sage',
    tomato: 'border-tomato/35 bg-tomato/10 text-tomato',
  }[tone]
  return (
    <Pressable
      disabled={disabled}
      onPress={onPress}
      className={`rounded-lg border px-3 py-2 ${styles} ${disabled ? 'opacity-50' : ''}`}
    >
      <Text className={`text-xs font-semibold ${styles.split(' ').pop()}`}>{label}</Text>
    </Pressable>
  )
}
