import { For, Show, createEffect, createSignal } from 'solid-js'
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
import {
  applyTrackingEvent,
  mode,
  tokenForOrderAccess,
  tokenForRestaurant,
  tokenForRider,
  upsertLiveOrder,
} from '../lib/store'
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
    case 'connecting':
    case 'reconnecting':
      return { label: 'Reconnecting', tone: 'saffron' }
    case 'closed':
      return { label: 'Stream closed', tone: 'neutral' }
    case 'error':
      return { label: 'Stream error', tone: 'tomato' }
    default:
      return { label: 'Idle', tone: 'neutral' }
  }
}

export function OrderInspector(props: OrderInspectorProps) {
  const [sseState, setSseState] = createSignal<SseConnectionState>('idle')
  const [lastEventTime, setLastEventTime] = createSignal<string | null>(null)
  const [actionBusy, setActionBusy] = createSignal(false)
  const [actionError, setActionError] = createSignal<string | null>(null)

  const [question, setQuestion] = createSignal('Where is my order?')
  const [aiBusy, setAiBusy] = createSignal(false)
  const [aiError, setAiError] = createSignal<string | null>(null)
  const [aiReply, setAiReply] = createSignal<SupportAskResponse | null>(null)

  // Reset AI answer when selecting another order and subscribe to live SSE when in live mode.
  createEffect(
    () => ({
      current: props.order,
      isLive: mode() === 'live',
      orderId: props.order?.id ?? null,
      status: props.order?.status ?? null,
    }),
    ({ current, isLive, status }) => {
      setAiReply(null)
      setAiError(null)
      setActionError(null)

      if (!current || !isLive || status === 'DELIVERED' || status === 'CANCELLED') {
        setSseState(current && isLive ? 'closed' : 'idle')
        return
      }

      const token = tokenForOrderAccess()
      if (!token) {
        setSseState('idle')
        return
      }

      return connectOrderStream(
        current.id,
        token,
        (ev) => {
          setLastEventTime(ev.timestamp)
          applyTrackingEvent(ev)
        },
        setSseState,
      )
    },
  )

  async function transitionTo(nextStatus: OrderStatus) {
    const current = props.order
    if (!current) return
    if (mode() !== 'live') {
      setActionError('Launch the eval sandbox or sign in to mutate live orders.')
      return
    }

    const token =
      nextStatus === 'PICKED_UP' || nextStatus === 'DELIVERED'
        ? tokenForRider(current.rider_id)
        : nextStatus === 'CANCELLED'
          ? tokenForOrderAccess()
          : tokenForRestaurant(current.restaurant_id)

    if (!token) {
      props.onOpenAuth()
      return
    }

    setActionBusy(true)
    setActionError(null)
    try {
      const res = await updateOrderStatus(current.id, nextStatus, token)
      upsertLiveOrder(res.data)
    } catch (err) {
      setActionError(formatError(err))
    } finally {
      setActionBusy(false)
    }
  }

  async function handleAsk(prompt?: string) {
    const current = props.order
    const q = (prompt ?? question()).trim()
    if (!current || !q) return
    setQuestion(q)
    setAiError(null)

    if (mode() !== 'live') {
      // Labeled sample response so visitors can preview the tool-grounded layout immediately.
      setAiReply({
        order_id: current.id,
        answer: `Sample preview: order ${shortId(current.id)} is ${current.status} (${current.payment_status}) with an estimated arrival of ${formatEta(current.eta_seconds)}. Launch the eval sandbox to query the live Gemini + tool pipeline.`,
        status: current.status,
        payment_status: current.payment_status,
        eta_seconds: current.eta_seconds,
        eta_at: current.eta_at,
        delay_reason: 'ON_TIME',
        delay_explanation: 'Sample reading — no delay threshold exceeded.',
        tools_used: ['getOrderStatus', 'getLiveLocationAndEta'],
        ai_fallback: true,
      })
      return
    }

    const token = tokenForOrderAccess()
    if (!token) {
      props.onOpenAuth()
      return
    }

    setAiBusy(true)
    try {
      const res = await askSupport(current.id, q, token)
      setAiReply(res.data)
    } catch (err) {
      setAiError(formatError(err))
    } finally {
      setAiBusy(false)
    }
  }

  const currentStepIndex = () => {
    const s = props.order?.status
    if (!s || s === 'CANCELLED') return -1
    return ORDER_STEPS.indexOf(s)
  }

  const streamMeta = () => sseBadge(sseState(), mode() === 'sample')

  return (
    <aside class="surface-sheet flex h-full min-w-0 flex-col">
      <div class="flex flex-wrap items-center justify-between gap-2 border-b border-line px-4 py-3 sm:px-5">
        <div class="flex items-center gap-2">
          <h2 class="text-sm font-semibold text-espresso">Order Inspector</h2>
          <Show when={props.order}>
            {(o) => <StatusPill tone={stepTone(o().status)}>{statusLabel(o().status)}</StatusPill>}
          </Show>
        </div>
        <StatusPill tone={streamMeta().tone} dot>
          {streamMeta().label}
        </StatusPill>
      </div>

      <Show
        when={props.order}
        fallback={
          <div class="flex flex-1 flex-col items-start justify-center gap-3 p-6 text-sm text-mineral">
            <p>Select an order on the map or place a new live order to inspect its status stream, ETA, and tool-grounded support answers.</p>
            <button type="button" class="ts-button" onClick={() => props.onOpenAuth()}>
              Spawn Eval Sandbox
            </button>
          </div>
        }
      >
        {(order) => (
          <div class="flex flex-1 flex-col gap-5 p-4 sm:p-5">
            {/* Key readout row */}
            <div class="grid grid-cols-2 gap-3 rounded-xl border border-line bg-sand/60 p-3.5 sm:grid-cols-3">
              <div>
                <p class="text-xs text-mineral">Order ID</p>
                <p class="mt-0.5 text-sm font-semibold text-espresso tabular-nums" title={order().id}>
                  {shortId(order().id)}
                </p>
              </div>
              <div>
                <p class="text-xs text-mineral">Live ETA</p>
                <p class="mt-0.5 text-sm font-semibold text-tomato tabular-nums">
                  {formatEta(order().eta_seconds)}
                </p>
              </div>
              <div class="col-span-2 sm:col-span-1">
                <p class="text-xs text-mineral">Total</p>
                <p class="mt-0.5 text-sm font-semibold text-espresso tabular-nums">
                  {formatMoney(order().total)}
                </p>
              </div>
            </div>

            {/* State machine rail */}
            <div>
              <div class="mb-2 flex items-center justify-between text-xs text-mineral">
                <span>Lifecycle</span>
                <span class="tabular-nums">
                  Payment: <strong class="font-medium text-espresso">{order().payment_status}</strong>
                </span>
              </div>
              <ol class="grid grid-cols-5 gap-1.5" aria-label="Order lifecycle progress">
                <For each={ORDER_STEPS}>
                  {(step, idx) => {
                    const reached = () => currentStepIndex() >= idx()
                    const isCurrent = () => order().status === step
                    return (
                      <li class="flex flex-col gap-1.5">
                        <span
                          class={`block h-1.5 rounded-full transition-colors ${
                            isCurrent()
                              ? 'bg-tomato'
                              : reached()
                                ? 'bg-sage'
                                : 'bg-sand-strong'
                          }`}
                        />
                        <span
                          class={`truncate text-[10px] leading-tight sm:text-[11px] ${
                            isCurrent() ? 'font-semibold text-espresso' : 'text-mineral'
                          }`}
                        >
                          {statusLabel(step)}
                        </span>
                      </li>
                    )
                  }}
                </For>
              </ol>
            </div>

            {/* Batch / Surge / Rider facts */}
            <dl class="grid grid-cols-2 gap-x-4 gap-y-2.5 border-y border-line py-3 text-xs">
              <div>
                <dt class="text-mineral">Assigned rider</dt>
                <dd class="mt-0.5 font-medium text-espresso tabular-nums">
                  {order().rider_id ? shortId(order().rider_id) : 'Awaiting dispatch'}
                </dd>
              </div>
              <div>
                <dt class="text-mineral">Surge</dt>
                <dd class="mt-0.5 font-medium text-espresso tabular-nums">
                  {(order().surge_multiplier ?? 1).toFixed(2)}×
                </dd>
              </div>
              <div>
                <dt class="text-mineral">Route batch</dt>
                <dd class="mt-0.5 font-medium text-espresso tabular-nums">
                  {order().batch_group_id ? shortId(order().batch_group_id) : 'Solo leg'}
                </dd>
              </div>
              <div>
                <dt class="text-mineral">Last event</dt>
                <dd class="mt-0.5 font-medium text-espresso tabular-nums">
                  {lastEventTime() ? formatClock(lastEventTime()) : formatClock(order().updated_at)}
                </dd>
              </div>
            </dl>

            {/* Legal next transitions */}
            <div class="space-y-2">
              <div class="flex flex-wrap gap-2">
                <Show when={order().status === 'PLACED'}>
                  <button
                    type="button"
                    disabled={actionBusy()}
                    onClick={() => transitionTo('ACCEPTED')}
                    class="rounded-lg border border-line-strong bg-linen px-3 py-1.5 text-xs font-medium text-espresso hover:bg-sand disabled:opacity-50 cursor-pointer"
                  >
                    Mark Accepted
                  </button>
                </Show>
                <Show when={order().status === 'ACCEPTED'}>
                  <button
                    type="button"
                    disabled={actionBusy()}
                    onClick={() => transitionTo('READY')}
                    class="rounded-lg border border-saffron/40 bg-saffron-soft px-3 py-1.5 text-xs font-semibold text-saffron hover:bg-saffron/20 disabled:opacity-50 cursor-pointer"
                  >
                    Mark Ready
                  </button>
                </Show>
                <Show when={order().status === 'READY' && order().rider_id}>
                  <button
                    type="button"
                    disabled={actionBusy()}
                    onClick={() => transitionTo('PICKED_UP')}
                    class="rounded-lg border border-line-strong bg-linen px-3 py-1.5 text-xs font-medium text-espresso hover:bg-sand disabled:opacity-50 cursor-pointer"
                  >
                    Mark Picked Up
                  </button>
                </Show>
                <Show when={order().status === 'PICKED_UP'}>
                  <button
                    type="button"
                    disabled={actionBusy()}
                    onClick={() => transitionTo('DELIVERED')}
                    class="rounded-lg border border-sage/40 bg-sage-soft px-3 py-1.5 text-xs font-semibold text-sage hover:bg-sage/20 disabled:opacity-50 cursor-pointer"
                  >
                    Mark Delivered
                  </button>
                </Show>
                <Show
                  when={
                    order().status === 'PLACED' ||
                    order().status === 'ACCEPTED' ||
                    order().status === 'READY'
                  }
                >
                  <button
                    type="button"
                    disabled={actionBusy()}
                    onClick={() => transitionTo('CANCELLED')}
                    class="rounded-lg border border-tomato/30 bg-tomato-soft px-3 py-1.5 text-xs font-medium text-tomato hover:bg-tomato/20 disabled:opacity-50 cursor-pointer"
                  >
                    Cancel Order
                  </button>
                </Show>
              </div>
              <Show when={actionError()}>
                {(err) => (
                  <p class="rounded-lg border border-tomato/25 bg-tomato-soft px-3 py-2 text-xs text-tomato">
                    {err()}
                  </p>
                )}
              </Show>
            </div>

            {/* Tool-grounded AI Support */}
            <div class="mt-auto space-y-2.5 border-t border-line pt-4">
              <div class="flex items-center justify-between gap-2">
                <h3 class="text-xs font-semibold text-espresso">AI Order Support</h3>
                <span class="text-[11px] text-mineral">Grounded in real tools</span>
              </div>

              <div class="flex flex-wrap gap-1.5">
                <button
                  type="button"
                  onClick={() => handleAsk('Where is my order?')}
                  class="rounded-full border border-line bg-sand/70 px-2.5 py-1 text-[11px] text-espresso hover:bg-sand cursor-pointer"
                >
                  Where is my order?
                </button>
                <button
                  type="button"
                  onClick={() => handleAsk('Why is it late?')}
                  class="rounded-full border border-line bg-sand/70 px-2.5 py-1 text-[11px] text-espresso hover:bg-sand cursor-pointer"
                >
                  Why is it late?
                </button>
              </div>

              <form
                class="flex items-center gap-2"
                onSubmit={(e) => {
                  e.preventDefault()
                  handleAsk()
                }}
              >
                <label for="support-question" class="sr-only">
                  Ask a question about this order
                </label>
                <input
                  id="support-question"
                  type="text"
                  value={question()}
                  onInput={(e) => setQuestion(e.currentTarget.value)}
                  placeholder="Ask about status, ETA, or delay..."
                  class="min-w-0 flex-1 rounded-lg border border-line-strong bg-linen px-3 py-2 text-sm text-espresso placeholder:text-mineral-soft"
                />
                <button
                  type="submit"
                  disabled={aiBusy()}
                  class="inline-flex h-10 w-10 shrink-0 items-center justify-center rounded-lg bg-espresso text-linen hover:bg-espresso/90 disabled:opacity-50 cursor-pointer"
                  aria-label="Send support question"
                >
                  <IconSend class="h-4 w-4" />
                </button>
              </form>

              <Show when={aiError()}>
                {(err) => (
                  <p class="rounded-lg border border-tomato/25 bg-tomato-soft px-3 py-2 text-xs text-tomato">
                    {err()}
                  </p>
                )}
              </Show>

              <Show when={aiReply()}>
                {(reply) => (
                  <div class="rounded-xl border border-line bg-sand/55 p-3 text-xs leading-relaxed text-espresso">
                    <p>{reply().answer}</p>
                    <div class="mt-2 flex flex-wrap items-center gap-1.5 text-[11px] text-mineral">
                      <For each={reply().tools_used}>
                        {(tool) => (
                          <span class="rounded border border-line bg-linen px-1.5 py-0.5 text-espresso">
                            {tool}
                          </span>
                        )}
                      </For>
                      <Show when={reply().ai_fallback}>
                        <span class="text-saffron font-medium">Deterministic fallback</span>
                      </Show>
                    </div>
                  </div>
                )}
              </Show>
            </div>
          </div>
        )}
      </Show>
    </aside>
  )
}
