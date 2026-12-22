import { For, Show, createMemo, createSignal } from 'solid-js'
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
import {
  activeOrders,
  evalActors,
  mode,
  navigate,
  session,
  setAuthDrawerOpen,
  setSelectedOrderId,
  upsertLiveOrder,
} from '../lib/store'
import type { OrderItemRequest } from '../lib/types'
import { IconCopy, IconRefresh } from '../components/Icons'
import { StatusPill } from '../components/StatusPill'

export function OrdersView() {
  const restaurants = createMemo(() => {
    const liveRests = evalActors()?.restaurants
    if (liveRests && liveRests.length > 0) {
      return liveRests.map((r, i) => ({ id: r.id, name: `Kitchen ${i + 1} (${shortId(r.id, 6)})` }))
    }
    return SAMPLE_RESTAURANTS.map((r) => ({ id: r.id, name: r.name }))
  })

  const [restaurantId, setRestaurantId] = createSignal(restaurants()[0]?.id ?? '')
  const [dropoffLat, setDropoffLat] = createSignal(12.9792)
  const [dropoffLng, setDropoffLng] = createSignal(77.6054)
  const [idempotencyKey, setIdempotencyKey] = createSignal(randomIdempotencyKey('web'))
  const [items, setItems] = createSignal<OrderItemRequest[]>([
    { name: 'Malabar Parotta Set', quantity: 2, unit_price: 9.5 },
    { name: 'Cardamom Lassi', quantity: 1, unit_price: 4.5 },
  ])

  const [busy, setBusy] = createSignal(false)
  const [error, setError] = createSignal<string | null>(null)
  const [resultNote, setResultNote] = createSignal<string | null>(null)
  const [lastOrder, setLastOrder] = createSignal<{ id: string; total: number } | null>(null)
  const [copied, setCopied] = createSignal(false)

  const orderTotal = createMemo(() =>
    items().reduce((sum, item) => sum + item.quantity * item.unit_price, 0),
  )

  const customerToken = () =>
    session()?.role === 'CUSTOMER' || session()?.role === 'ADMIN'
      ? session()!.token
      : evalActors()?.customers[0]?.token ?? null

  function updateItem(idx: number, patch: Partial<OrderItemRequest>) {
    setItems((prev) => prev.map((it, i) => (i === idx ? { ...it, ...patch } : it)))
  }

  async function submitOrder(reuseKey: boolean) {
    setError(null)
    setResultNote(null)

    const token = customerToken()
    if (!token || mode() !== 'live') {
      setAuthDrawerOpen(true)
      return
    }

    const activeRestId =
      restaurants().some((r) => r.id === restaurantId()) ? restaurantId() : restaurants()[0]?.id
    if (!activeRestId) {
      setError('Spawn eval actors or select a valid restaurant UUID first.')
      return
    }

    const key = reuseKey ? idempotencyKey() : randomIdempotencyKey('web')
    if (!reuseKey) setIdempotencyKey(key)

    setBusy(true)
    try {
      const { order, replayed, status, elapsedMs } = await createOrder(
        {
          restaurant_id: activeRestId,
          dropoff_lat: dropoffLat(),
          dropoff_lng: dropoffLng(),
          items: items().filter((it) => it.name.trim().length > 0 && it.quantity >= 1),
        },
        key,
        token,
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

  const webhookSnippet = createMemo(() => {
    const o = lastOrder() ?? (activeOrders()[0] ? { id: activeOrders()[0].id, total: activeOrders()[0].total } : null)
    const id = o?.id ?? '<order_id>'
    const total = o ? o.total.toFixed(2) : '23.50'
    return `# Sign externally with PAYMENT_WEBHOOK_SECRET (never stored in browser JS)
TS=$(date +%s)
BODY='{"id":"evt_${id.slice(0, 8)}","type":"payment.succeeded","data":{"order_id":"${id}","amount":${total}}}'
SIG=$(printf '%s.%s' "$TS" "$BODY" | openssl dgst -sha256 -hmac "$PAYMENT_WEBHOOK_SECRET" -hex | awk '{print $2}')
curl -X POST "${API_BASE_URL}/api/payments/webhook" \\
  -H "Content-Type: application/json" \\
  -H "X-Signature: t=$TS,v1=$SIG" \\
  -d "$BODY"`
  })

  async function copyWebhook() {
    try {
      await navigator.clipboard.writeText(webhookSnippet())
      setCopied(true)
      setTimeout(() => setCopied(false), 1800)
    } catch {
      setCopied(false)
    }
  }

  return (
    <div class="grid grid-cols-1 gap-6 lg:grid-cols-[minmax(0,1.05fr)_minmax(0,1fr)]">
      {/* Create Order Form */}
      <section class="surface-sheet min-w-0 p-5 sm:p-6">
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div>
            <h1 class="text-xl font-medium text-espresso">Create Idempotent Order</h1>
            <p class="mt-1 text-sm text-mineral">
              Every request sends an explicit <code class="rounded bg-sand px-1.5 py-0.5 text-xs text-espresso">Idempotency-Key</code>. Replay the same key to verify zero duplicate rows.
            </p>
          </div>
          <StatusPill tone={mode() === 'live' ? 'sage' : 'saffron'} dot>
            {mode() === 'live' ? 'Live API' : 'Sandbox required'}
          </StatusPill>
        </div>

        <form
          class="mt-5 space-y-4"
          onSubmit={(e) => {
            e.preventDefault()
            submitOrder(true)
          }}
        >
          <div class="grid gap-3 sm:grid-cols-2">
            <label class="block text-xs font-medium text-mineral sm:col-span-2">
              Restaurant
              <select
                value={restaurantId()}
                onChange={(e) => setRestaurantId(e.currentTarget.value)}
                class="mt-1 w-full rounded-lg border border-line-strong bg-linen px-3 py-2 text-sm text-espresso"
              >
                <For each={restaurants()}>
                  {(rest) => <option value={rest.id}>{rest.name}</option>}
                </For>
              </select>
            </label>
            <label class="block text-xs font-medium text-mineral">
              Dropoff latitude
              <input
                type="number"
                step="0.0001"
                value={dropoffLat()}
                onInput={(e) => setDropoffLat(Number(e.currentTarget.value))}
                class="mt-1 w-full rounded-lg border border-line-strong bg-linen px-3 py-2 text-sm text-espresso tabular-nums"
              />
            </label>
            <label class="block text-xs font-medium text-mineral">
              Dropoff longitude
              <input
                type="number"
                step="0.0001"
                value={dropoffLng()}
                onInput={(e) => setDropoffLng(Number(e.currentTarget.value))}
                class="mt-1 w-full rounded-lg border border-line-strong bg-linen px-3 py-2 text-sm text-espresso tabular-nums"
              />
            </label>
          </div>

          <div class="space-y-2">
            <div class="flex items-center justify-between">
              <span class="text-xs font-medium text-mineral">Order items</span>
              <button
                type="button"
                onClick={() =>
                  setItems((prev) => [...prev, { name: 'Spice Chai', quantity: 1, unit_price: 3.5 }])
                }
                class="text-xs font-medium text-tomato hover:underline cursor-pointer"
              >
                + Add item
              </button>
            </div>
            <For each={items()}>
              {(item, idx) => (
                <div class="grid grid-cols-[minmax(0,1fr)_4.5rem_5.5rem] gap-2 sm:grid-cols-[minmax(0,1fr)_5rem_6rem]">
                  <input
                    type="text"
                    required
                    value={item.name}
                    onInput={(e) => updateItem(idx(), { name: e.currentTarget.value })}
                    class="rounded-lg border border-line-strong bg-linen px-3 py-2 text-sm text-espresso"
                    aria-label={`Item ${idx() + 1} name`}
                  />
                  <input
                    type="number"
                    min="1"
                    required
                    value={item.quantity}
                    onInput={(e) => updateItem(idx(), { quantity: Number(e.currentTarget.value) })}
                    class="rounded-lg border border-line-strong bg-linen px-2 py-2 text-sm text-espresso tabular-nums"
                    aria-label={`Item ${idx() + 1} quantity`}
                  />
                  <input
                    type="number"
                    min="0"
                    step="0.5"
                    required
                    value={item.unit_price}
                    onInput={(e) => updateItem(idx(), { unit_price: Number(e.currentTarget.value) })}
                    class="rounded-lg border border-line-strong bg-linen px-2 py-2 text-sm text-espresso tabular-nums"
                    aria-label={`Item ${idx() + 1} unit price`}
                  />
                </div>
              )}
            </For>
          </div>

          <label class="block text-xs font-medium text-mineral">
            Idempotency-Key
            <div class="mt-1 flex items-center gap-2">
              <input
                type="text"
                required
                value={idempotencyKey()}
                onInput={(e) => setIdempotencyKey(e.currentTarget.value)}
                class="min-w-0 flex-1 rounded-lg border border-line-strong bg-linen px-3 py-2 text-sm text-espresso tabular-nums"
              />
              <button
                type="button"
                onClick={() => setIdempotencyKey(randomIdempotencyKey('web'))}
                class="inline-flex h-10 w-10 shrink-0 items-center justify-center rounded-lg border border-line-strong bg-linen text-espresso hover:bg-sand cursor-pointer"
                aria-label="Generate new idempotency key"
                title="New key"
              >
                <IconRefresh />
              </button>
            </div>
          </label>

          <div class="flex flex-wrap items-center justify-between gap-3 border-t border-line pt-4">
            <div>
              <p class="text-xs text-mineral">Computed total</p>
              <p class="text-lg font-semibold text-espresso tabular-nums">{formatMoney(orderTotal())}</p>
            </div>
            <div class="flex flex-wrap gap-2">
              <button
                type="button"
                disabled={busy()}
                onClick={() => submitOrder(true)}
                class="rounded-lg border border-line-strong bg-linen px-4 py-2.5 text-sm font-medium text-espresso hover:bg-sand disabled:opacity-50 cursor-pointer"
              >
                Replay Same Key
              </button>
              <button
                type="button"
                disabled={busy()}
                onClick={() => submitOrder(false)}
                class="ts-button"
              >
                {busy() ? 'Sending…' : 'Place Order'}
              </button>
            </div>
          </div>
        </form>

        <Show when={error()}>
          {(err) => (
            <p class="mt-4 rounded-lg border border-tomato/25 bg-tomato-soft px-3 py-2 text-xs text-tomato">
              {err()}
            </p>
          )}
        </Show>

        <Show when={resultNote()}>
          {(note) => (
            <p class="mt-4 rounded-lg border border-sage/25 bg-sage-soft px-3 py-2 text-xs text-sage tabular-nums">
              {note()}
            </p>
          )}
        </Show>
      </section>

      {/* Right column: Orders list + External signed webhook snippet */}
      <div class="space-y-6">
        <section class="surface-sheet overflow-hidden">
          <div class="flex items-center justify-between border-b border-line px-5 py-3.5">
            <h2 class="text-sm font-semibold text-espresso">
              {mode() === 'live' ? 'Your Live Orders' : 'Sample Orders'}
            </h2>
            <span class="text-xs text-mineral tabular-nums">{activeOrders().length} orders</span>
          </div>
          <div class="divide-y divide-line">
            <For each={activeOrders()}>
              {(order) => (
                <button
                  type="button"
                  onClick={() => {
                    setSelectedOrderId(order.id)
                    navigate('dispatch')
                  }}
                  class="flex w-full flex-wrap items-center justify-between gap-2 px-5 py-3.5 text-left transition hover:bg-sand/55 cursor-pointer"
                >
                  <div class="min-w-0">
                    <p class="text-sm font-semibold text-espresso tabular-nums">
                      {shortId(order.id, 12)}
                      <Show when={order.batch_group_id}>
                        <span class="ml-2 rounded bg-saffron-soft px-1.5 py-0.5 text-[11px] font-medium text-saffron">
                          Batched
                        </span>
                      </Show>
                    </p>
                    <p class="mt-0.5 text-xs text-mineral tabular-nums">
                      {formatMoney(order.total)} · Payment {order.payment_status} · ETA {formatEta(order.eta_seconds)}
                    </p>
                  </div>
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
                </button>
              )}
            </For>
            <Show when={activeOrders().length === 0}>
              <p class="px-5 py-6 text-sm text-mineral">
                No live orders placed yet. Submit the form to create one and watch it appear on the dispatch map.
              </p>
            </Show>
          </div>
        </section>

        <section class="surface-sheet p-5">
          <div class="flex flex-wrap items-center justify-between gap-2">
            <div>
              <h2 class="text-sm font-semibold text-espresso">Signed Payment Webhook</h2>
              <p class="mt-0.5 text-xs text-mineral">
                Webhook secrets never ship in browser code. Sign <code class="rounded bg-sand px-1 py-0.5 text-espresso">payment.succeeded</code> externally to auto-accept <code class="rounded bg-sand px-1 py-0.5 text-espresso">PLACED → ACCEPTED</code>.
              </p>
            </div>
            <button
              type="button"
              onClick={copyWebhook}
              class="inline-flex items-center gap-1.5 rounded-lg border border-line-strong bg-linen px-3 py-1.5 text-xs font-medium text-espresso hover:bg-sand cursor-pointer"
            >
              <IconCopy class="h-3.5 w-3.5" />
              {copied() ? 'Copied' : 'Copy curl'}
            </button>
          </div>
          <pre class="mt-3 overflow-x-auto rounded-xl border border-line bg-espresso p-3.5 text-[11px] leading-relaxed text-[#f6f2ea] tabular-nums">
            <code>{webhookSnippet()}</code>
          </pre>
        </section>
      </div>
    </div>
  )
}
