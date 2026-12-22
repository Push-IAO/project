import { createSignal } from 'solid-js'
import { checkHealthLive } from './api'
import type { DocId } from './docsIndex'
import { SAMPLE_ORDERS } from './sampleData'
import type { EvalActorsResponse, OrderResponse, OrderTrackingEvent, Role } from './types'

export type RouteKey = 'dispatch' | 'orders' | 'rider' | 'ops' | 'docs'
export type DataMode = 'sample' | 'live'

export interface AuthSession {
  id: string
  email: string
  displayName: string
  role: Role
  token: string
}

export interface HealthState {
  status: 'checking' | 'up' | 'down'
  latencyMs: number | null
  checkedAt: string | null
}

const STORAGE_KEY = 'tomato.dispatch.session.v1'

interface PersistedState {
  session: AuthSession | null
  evalActors: EvalActorsResponse | null
  liveOrders: OrderResponse[]
  mode: DataMode
}

function loadPersisted(): PersistedState {
  try {
    const raw = localStorage.getItem(STORAGE_KEY)
    if (!raw) return { session: null, evalActors: null, liveOrders: [], mode: 'sample' }
    const parsed = JSON.parse(raw) as Partial<PersistedState>
    return {
      session: parsed.session ?? null,
      evalActors: parsed.evalActors ?? null,
      liveOrders: Array.isArray(parsed.liveOrders) ? parsed.liveOrders : [],
      mode: parsed.mode === 'live' && (parsed.session || parsed.evalActors) ? 'live' : 'sample',
    }
  } catch {
    return { session: null, evalActors: null, liveOrders: [], mode: 'sample' }
  }
}

function parseHashState(): { route: RouteKey; docId: DocId } {
  const raw = window.location.hash.replace(/^#\/?/, '')
  const [pathPart, queryPart] = raw.split('?')
  const params = new URLSearchParams(queryPart ?? '')
  const docParam = params.get('doc') as DocId | null
  const validDocs: DocId[] = [
    'overview',
    'architecture',
    'decisions',
    'metrics',
    'backend-api',
    'keepalive-worker',
    'contributing',
    'security',
    'code-of-conduct',
  ]
  const docId: DocId = docParam && validDocs.includes(docParam) ? docParam : 'overview'
  if (pathPart === 'orders' || pathPart === 'rider' || pathPart === 'ops' || pathPart === 'docs') {
    return { route: pathPart, docId }
  }
  return { route: 'dispatch', docId }
}

const initial = loadPersisted()
const initialHash = parseHashState()

export const [route, setRouteSignal] = createSignal<RouteKey>(initialHash.route)
export const [activeDocId, setActiveDocId] = createSignal<DocId>(initialHash.docId)
export const [mode, setModeSignal] = createSignal<DataMode>(initial.mode)
export const [session, setSessionSignal] = createSignal<AuthSession | null>(initial.session)
export const [evalActors, setEvalActorsSignal] = createSignal<EvalActorsResponse | null>(initial.evalActors)
export const [liveOrders, setLiveOrdersSignal] = createSignal<OrderResponse[]>(initial.liveOrders)
export const [selectedOrderId, setSelectedOrderId] = createSignal<string>(
  initial.mode === 'live' && initial.liveOrders.length > 0
    ? initial.liveOrders[0].id
    : SAMPLE_ORDERS[0].id,
)
export const [selectedRiderId, setSelectedRiderId] = createSignal<string>(
  initial.evalActors?.riders[0]?.id ?? 'rider-arjun',
)
export const [authDrawerOpen, setAuthDrawerOpen] = createSignal(false)
export const [health, setHealth] = createSignal<HealthState>({
  status: 'checking',
  latencyMs: null,
  checkedAt: null,
})

function persist() {
  try {
    const payload: PersistedState = {
      session: session(),
      evalActors: evalActors(),
      liveOrders: liveOrders().slice(0, 25),
      mode: mode(),
    }
    localStorage.setItem(STORAGE_KEY, JSON.stringify(payload))
  } catch {
    // Ignore storage quota errors in private browsing.
  }
}

export function navigate(next: RouteKey) {
  setRouteSignal(next)
  window.location.hash =
    next === 'dispatch'
      ? '#/'
      : next === 'docs'
        ? `#/docs?doc=${activeDocId()}`
        : `#/${next}`
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

export function navigateDoc(docId: DocId) {
  setActiveDocId(docId)
  setRouteSignal('docs')
  window.location.hash = `#/docs?doc=${docId}`
}

window.addEventListener('hashchange', () => {
  const next = parseHashState()
  setRouteSignal(next.route)
  setActiveDocId(next.docId)
})

export function setMode(next: DataMode) {
  setModeSignal(next)
  if (next === 'sample') {
    setSelectedOrderId(SAMPLE_ORDERS[0].id)
  } else if (liveOrders().length > 0) {
    setSelectedOrderId(liveOrders()[0].id)
  }
  persist()
}

export function setSession(next: AuthSession | null) {
  setSessionSignal(next)
  if (next) setModeSignal('live')
  persist()
}

export function setEvalActors(next: EvalActorsResponse | null) {
  setEvalActorsSignal(next)
  if (next) {
    setModeSignal('live')
    if (next.riders[0]) setSelectedRiderId(next.riders[0].id)
  }
  persist()
}

export function upsertLiveOrder(order: OrderResponse) {
  setLiveOrdersSignal((prev) => {
    const idx = prev.findIndex((o) => o.id === order.id)
    if (idx === -1) return [order, ...prev].slice(0, 25)
    const copy = [...prev]
    copy[idx] = order
    return copy
  })
  setSelectedOrderId(order.id)
  setModeSignal('live')
  persist()
}

export function applyTrackingEvent(event: OrderTrackingEvent) {
  setLiveOrdersSignal((prev) => {
    const idx = prev.findIndex((o) => o.id === event.order_id)
    if (idx === -1) return prev
    const existing = prev[idx]
    const updated: OrderResponse = {
      ...existing,
      status: event.status,
      payment_status: event.payment_status,
      rider_id: event.rider_id ?? existing.rider_id,
      eta_seconds: event.eta_seconds ?? existing.eta_seconds,
      eta_at: event.eta_at ?? existing.eta_at,
      rider_location:
        event.rider_lat != null && event.rider_lng != null
          ? {
              lat: event.rider_lat,
              lng: event.rider_lng,
              last_seen_at: event.timestamp,
              online: event.rider_online ?? true,
            }
          : existing.rider_location,
      updated_at: event.timestamp,
    }
    const copy = [...prev]
    copy[idx] = updated
    return copy
  })
  persist()
}

export function clearSession() {
  setSessionSignal(null)
  setEvalActorsSignal(null)
  setLiveOrdersSignal([])
  setModeSignal('sample')
  setSelectedOrderId(SAMPLE_ORDERS[0].id)
  persist()
}

export function activeOrders(): OrderResponse[] {
  return mode() === 'live' ? liveOrders() : SAMPLE_ORDERS
}

export function tokenForOrderAccess(): string | null {
  return (
    session()?.token ??
    evalActors()?.customers[0]?.token ??
    evalActors()?.restaurants[0]?.token ??
    evalActors()?.riders[0]?.token ??
    null
  )
}

export function tokenForRestaurant(restaurantId?: string): string | null {
  const s = session()
  if (s && (s.role === 'ADMIN' || (s.role === 'RESTAURANT' && (!restaurantId || s.id === restaurantId)))) {
    return s.token
  }
  const matched = evalActors()?.restaurants.find((r) => r.id === restaurantId)
  return matched?.token ?? evalActors()?.restaurants[0]?.token ?? s?.token ?? null
}

export function tokenForRider(riderId?: string | null): string | null {
  const s = session()
  if (s && (s.role === 'ADMIN' || (s.role === 'RIDER' && (!riderId || s.id === riderId)))) {
    return s.token
  }
  const matched = evalActors()?.riders.find((r) => r.id === riderId)
  return matched?.token ?? evalActors()?.riders[0]?.token ?? s?.token ?? null
}

export async function refreshHealth() {
  setHealth((prev) => ({ ...prev, status: prev.checkedAt ? prev.status : 'checking' }))
  try {
    const res = await checkHealthLive()
    setHealth({
      status: res.data.status === 'UP' ? 'up' : 'down',
      latencyMs: res.elapsedMs,
      checkedAt: new Date().toISOString(),
    })
  } catch {
    setHealth({
      status: 'down',
      latencyMs: null,
      checkedAt: new Date().toISOString(),
    })
  }
}
