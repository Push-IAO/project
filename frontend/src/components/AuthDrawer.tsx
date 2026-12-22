import { Show, createSignal } from 'solid-js'
import { login, register, spawnEvalActors } from '../lib/api'
import { formatError, shortId } from '../lib/format'
import { CITY_CENTER } from '../lib/sampleData'
import {
  clearSession,
  evalActors,
  session,
  setEvalActors,
  setSession,
} from '../lib/store'
import type { Role } from '../lib/types'
import { IconClose } from './Icons'
import { StatusPill } from './StatusPill'

interface AuthDrawerProps {
  open: boolean
  onClose: () => void
}

type TabKey = 'sandbox' | 'signin' | 'register'

export function AuthDrawer(props: AuthDrawerProps) {
  const [tab, setTab] = createSignal<TabKey>('sandbox')
  const [busy, setBusy] = createSignal(false)
  const [error, setError] = createSignal<string | null>(null)
  const [message, setMessage] = createSignal<string | null>(null)

  const [email, setEmail] = createSignal('')
  const [password, setPassword] = createSignal('')
  const [displayName, setDisplayName] = createSignal('')
  const [role, setRole] = createSignal<Role>('CUSTOMER')

  const [riderCount, setRiderCount] = createSignal(4)
  const [restCount, setRestCount] = createSignal(2)
  const [custCount, setCustCount] = createSignal(2)
  const [capacity, setCapacity] = createSignal(2)

  async function handleSpawnSandbox(e: Event) {
    e.preventDefault()
    setBusy(true)
    setError(null)
    setMessage(null)
    try {
      const res = await spawnEvalActors({
        riders: riderCount(),
        restaurants: restCount(),
        customers: custCount(),
        near: CITY_CENTER,
        rider_capacity: capacity(),
      })
      setEvalActors(res.data)
      setMessage(
        `Provisioned ${res.data.riders.length} riders, ${res.data.restaurants.length} restaurants, and ${res.data.customers.length} customers on the live API.`,
      )
    } catch (err) {
      setError(formatError(err))
    } finally {
      setBusy(false)
    }
  }

  async function handleSignIn(e: Event) {
    e.preventDefault()
    setBusy(true)
    setError(null)
    setMessage(null)
    try {
      const res = await login(email().trim(), password())
      setSession({
        id: res.data.id,
        email: res.data.email,
        displayName: res.data.display_name,
        role: res.data.role,
        token: res.data.token,
      })
      setMessage(`Signed in as ${res.data.display_name} (${res.data.role}).`)
      props.onClose()
    } catch (err) {
      setError(formatError(err))
    } finally {
      setBusy(false)
    }
  }

  async function handleRegister(e: Event) {
    e.preventDefault()
    setBusy(true)
    setError(null)
    setMessage(null)
    try {
      const extra =
        role() === 'RESTAURANT'
          ? { restaurant_name: displayName().trim() || 'Demo Kitchen', lat: CITY_CENTER.lat, lng: CITY_CENTER.lng }
          : role() === 'RIDER'
            ? { capacity: 2 }
            : undefined
      const res = await register(email().trim(), password(), displayName().trim(), role(), extra)
      setSession({
        id: res.data.id,
        email: res.data.email,
        displayName: res.data.display_name,
        role: res.data.role,
        token: res.data.token,
      })
      setMessage(`Account created for ${res.data.display_name} (${res.data.role}).`)
      props.onClose()
    } catch (err) {
      setError(formatError(err))
    } finally {
      setBusy(false)
    }
  }

  return (
    <Show when={props.open}>
      <div
        class="fixed inset-0 z-50 flex items-end justify-center bg-espresso/40 p-0 backdrop-blur-[2px] sm:items-center sm:p-4"
        role="dialog"
        aria-modal="true"
        aria-label="Connect live backend"
        onClick={(e) => {
          if (e.target === e.currentTarget) props.onClose()
        }}
      >
        <div class="max-h-[92svh] w-full overflow-y-auto rounded-t-2xl border border-line bg-linen p-5 shadow-xl sm:max-w-lg sm:rounded-2xl sm:p-6">
          <div class="flex items-start justify-between gap-4">
            <div>
              <h2 class="text-lg font-semibold text-espresso">Connect to Live Dispatch</h2>
              <p class="mt-0.5 text-sm text-mineral">
                Spawn eval actors in one click or sign in with your own JWT account.
              </p>
            </div>
            <button
              type="button"
              onClick={props.onClose}
              class="inline-flex h-9 w-9 items-center justify-center rounded-lg border border-line text-mineral hover:bg-sand cursor-pointer"
              aria-label="Close dialog"
            >
              <IconClose />
            </button>
          </div>

          {/* Tab selector */}
          <div class="mt-5 grid grid-cols-3 gap-1 rounded-xl bg-sand p-1" role="tablist">
            {(
              [
                ['sandbox', 'Eval Sandbox'],
                ['signin', 'Sign In'],
                ['register', 'Register'],
              ] as Array<[TabKey, string]>
            ).map(([key, label]) => (
              <button
                type="button"
                role="tab"
                aria-selected={tab() === key ? 'true' : 'false'}
                onClick={() => {
                  setTab(key)
                  setError(null)
                  setMessage(null)
                }}
                class={`rounded-lg px-2 py-2 text-xs font-semibold transition sm:text-sm cursor-pointer ${
                  tab() === key
                    ? 'bg-linen text-espresso shadow-xs'
                    : 'text-mineral hover:text-espresso'
                }`}
              >
                {label}
              </button>
            ))}
          </div>

          <Show when={tab() === 'sandbox'}>
            <form class="mt-5 space-y-4" onSubmit={handleSpawnSandbox}>
              <p class="text-xs leading-relaxed text-mineral">
                Calls <code class="rounded bg-sand px-1.5 py-0.5 text-espresso">POST /api/eval/actors</code> around Bangalore (<span class="tabular-nums">12.9716, 77.5946</span>) and stores scoped JWT tokens locally in your browser.
              </p>
              <div class="grid grid-cols-2 gap-3 sm:grid-cols-4">
                <label class="block text-xs font-medium text-mineral">
                  Riders
                  <input
                    type="number"
                    min="0"
                    max="20"
                    value={riderCount()}
                    onInput={(e) => setRiderCount(Number(e.currentTarget.value))}
                    class="mt-1 w-full rounded-lg border border-line-strong bg-linen px-3 py-2 text-sm text-espresso tabular-nums"
                  />
                </label>
                <label class="block text-xs font-medium text-mineral">
                  Kitchens
                  <input
                    type="number"
                    min="1"
                    max="10"
                    value={restCount()}
                    onInput={(e) => setRestCount(Number(e.currentTarget.value))}
                    class="mt-1 w-full rounded-lg border border-line-strong bg-linen px-3 py-2 text-sm text-espresso tabular-nums"
                  />
                </label>
                <label class="block text-xs font-medium text-mineral">
                  Customers
                  <input
                    type="number"
                    min="1"
                    max="10"
                    value={custCount()}
                    onInput={(e) => setCustCount(Number(e.currentTarget.value))}
                    class="mt-1 w-full rounded-lg border border-line-strong bg-linen px-3 py-2 text-sm text-espresso tabular-nums"
                  />
                </label>
                <label class="block text-xs font-medium text-mineral">
                  Capacity
                  <input
                    type="number"
                    min="1"
                    max="5"
                    value={capacity()}
                    onInput={(e) => setCapacity(Number(e.currentTarget.value))}
                    class="mt-1 w-full rounded-lg border border-line-strong bg-linen px-3 py-2 text-sm text-espresso tabular-nums"
                  />
                </label>
              </div>
              <button type="submit" disabled={busy()} class="ts-button w-full">
                {busy() ? 'Provisioning actors…' : 'Spawn Live Sandbox'}
              </button>
            </form>
          </Show>

          <Show when={tab() === 'signin'}>
            <form class="mt-5 space-y-3.5" onSubmit={handleSignIn}>
              <label class="block text-xs font-medium text-mineral">
                Email
                <input
                  type="email"
                  required
                  value={email()}
                  onInput={(e) => setEmail(e.currentTarget.value)}
                  class="mt-1 w-full rounded-lg border border-line-strong bg-linen px-3 py-2 text-sm text-espresso"
                  placeholder="you@example.com"
                />
              </label>
              <label class="block text-xs font-medium text-mineral">
                Password
                <input
                  type="password"
                  required
                  value={password()}
                  onInput={(e) => setPassword(e.currentTarget.value)}
                  class="mt-1 w-full rounded-lg border border-line-strong bg-linen px-3 py-2 text-sm text-espresso"
                />
              </label>
              <button type="submit" disabled={busy()} class="ts-button ts-button-dark w-full">
                {busy() ? 'Signing in…' : 'Sign In'}
              </button>
            </form>
          </Show>

          <Show when={tab() === 'register'}>
            <form class="mt-5 space-y-3.5" onSubmit={handleRegister}>
              <label class="block text-xs font-medium text-mineral">
                Display name
                <input
                  type="text"
                  required
                  value={displayName()}
                  onInput={(e) => setDisplayName(e.currentTarget.value)}
                  class="mt-1 w-full rounded-lg border border-line-strong bg-linen px-3 py-2 text-sm text-espresso"
                  placeholder="Asha Verma"
                />
              </label>
              <label class="block text-xs font-medium text-mineral">
                Email
                <input
                  type="email"
                  required
                  value={email()}
                  onInput={(e) => setEmail(e.currentTarget.value)}
                  class="mt-1 w-full rounded-lg border border-line-strong bg-linen px-3 py-2 text-sm text-espresso"
                />
              </label>
              <div class="grid grid-cols-1 gap-3 sm:grid-cols-2">
                <label class="block text-xs font-medium text-mineral">
                  Password (min 8 chars)
                  <input
                    type="password"
                    required
                    minlength={8}
                    value={password()}
                    onInput={(e) => setPassword(e.currentTarget.value)}
                    class="mt-1 w-full rounded-lg border border-line-strong bg-linen px-3 py-2 text-sm text-espresso"
                  />
                </label>
                <label class="block text-xs font-medium text-mineral">
                  Role
                  <select
                    value={role()}
                    onChange={(e) => setRole(e.currentTarget.value as Role)}
                    class="mt-1 w-full rounded-lg border border-line-strong bg-linen px-3 py-2 text-sm text-espresso"
                  >
                    <option value="CUSTOMER">Customer</option>
                    <option value="RESTAURANT">Restaurant</option>
                    <option value="RIDER">Rider</option>
                  </select>
                </label>
              </div>
              <button type="submit" disabled={busy()} class="ts-button ts-button-sage w-full">
                {busy() ? 'Creating account…' : 'Create Account'}
              </button>
            </form>
          </Show>

          <Show when={error()}>
            {(err) => (
              <p class="mt-4 rounded-lg border border-tomato/25 bg-tomato-soft px-3 py-2 text-xs text-tomato">
                {err()}
              </p>
            )}
          </Show>

          <Show when={message()}>
            {(msg) => (
              <p class="mt-4 rounded-lg border border-sage/25 bg-sage-soft px-3 py-2 text-xs text-sage">
                {msg()}
              </p>
            )}
          </Show>

          {/* Current session footer */}
          <Show when={session() || evalActors()}>
            <div class="mt-5 flex flex-wrap items-center justify-between gap-3 border-t border-line pt-4 text-xs">
              <div class="flex flex-wrap items-center gap-2">
                <StatusPill tone="sage" dot>
                  Live session active
                </StatusPill>
                <Show when={session()}>
                  {(s) => <span class="text-mineral">{s().displayName} ({s().role})</span>}
                </Show>
                <Show when={evalActors()}>
                  {(ea) => (
                    <span class="text-mineral tabular-nums">
                      {ea().riders.length}R / {ea().restaurants.length}K / {ea().customers.length}C
                      {ea().customers[0] ? ` · ${shortId(ea().customers[0].id)}` : ''}
                    </span>
                  )}
                </Show>
              </div>
              <button
                type="button"
                onClick={() => {
                  clearSession()
                  setMessage('Cleared local session. Switched back to sample preview.')
                }}
                class="font-medium text-tomato hover:underline cursor-pointer"
              >
                Reset to sample
              </button>
            </div>
          </Show>
        </div>
      </div>
    </Show>
  )
}
