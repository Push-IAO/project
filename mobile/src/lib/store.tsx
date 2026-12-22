import AsyncStorage from '@react-native-async-storage/async-storage'
import React, { createContext, useCallback, useContext, useEffect, useMemo, useState } from 'react'
import { checkHealthLive } from './api'
import type { DocId } from './docsIndex'
import { SAMPLE_ORDERS, SAMPLE_RIDERS_INITIAL } from './sampleData'
import type {
  EvalActorsResponse,
  OrderResponse,
  OrderTrackingEvent,
  Role,
  TabKey,
} from './types'

export interface SessionState {
  id: string
  email: string
  displayName: string
  role: Role
  token: string
}

export interface HealthState {
  status: 'unknown' | 'up' | 'down'
  latencyMs: number | null
  checkedAt: string | null
}

interface PersistedSlice {
  session: SessionState | null
  evalActors: EvalActorsResponse | null
  liveOrders: OrderResponse[]
  mode: 'sample' | 'live'
}

const STORAGE_KEY = 'tomato.dispatch.mobile.v1'

interface AppStoreValue {
  hydrated: boolean
  activeTab: TabKey
  setActiveTab: (tab: TabKey) => void
  activeDocId: DocId
  setActiveDocId: (docId: DocId) => void
  navigateDoc: (docId: DocId) => void
  authModalOpen: boolean
  setAuthModalOpen: (open: boolean) => void
  mode: 'sample' | 'live'
  setMode: (next: 'sample' | 'live') => void
  session: SessionState | null
  setSession: (next: SessionState | null) => void
  evalActors: EvalActorsResponse | null
  setEvalActors: (next: EvalActorsResponse | null) => void
  liveOrders: OrderResponse[]
  activeOrders: OrderResponse[]
  selectedOrderId: string
  setSelectedOrderId: (id: string) => void
  selectedRiderId: string
  setSelectedRiderId: (id: string) => void
  health: HealthState
  refreshHealth: () => Promise<void>
  upsertLiveOrder: (order: OrderResponse) => void
  applyTrackingEvent: (ev: OrderTrackingEvent) => void
  clearWorkspace: () => void
  tokenForOrderAccess: () => string | null
  tokenForRestaurant: (restaurantId: string) => string | null
  tokenForRider: (riderId: string | null) => string | null
}

const AppStoreContext = createContext<AppStoreValue | null>(null)

export function AppStoreProvider({ children }: { children: React.ReactNode }) {
  const [hydrated, setHydrated] = useState(false)
  const [activeTab, setActiveTab] = useState<TabKey>('dispatch')
  const [activeDocId, setActiveDocId] = useState<DocId>('overview')
  const [authModalOpen, setAuthModalOpen] = useState(false)
  const [mode, setMode] = useState<'sample' | 'live'>('sample')
  const [session, setSession] = useState<SessionState | null>(null)
  const [evalActors, setEvalActors] = useState<EvalActorsResponse | null>(null)
  const [liveOrders, setLiveOrders] = useState<OrderResponse[]>([])
  const [selectedOrderId, setSelectedOrderId] = useState<string>(SAMPLE_ORDERS[0].id)
  const [selectedRiderId, setSelectedRiderId] = useState<string>(SAMPLE_RIDERS_INITIAL[0].id)
  const [health, setHealth] = useState<HealthState>({
    status: 'unknown',
    latencyMs: null,
    checkedAt: null,
  })

  // Hydrate persisted session & eval actors once on launch.
  useEffect(() => {
    let active = true
    void (async () => {
      try {
        const raw = await AsyncStorage.getItem(STORAGE_KEY)
        if (!active || !raw) return
        const parsed = JSON.parse(raw) as Partial<PersistedSlice>
        if (parsed.session) setSession(parsed.session)
        if (parsed.evalActors) {
          setEvalActors(parsed.evalActors)
          if (parsed.evalActors.riders[0]) {
            setSelectedRiderId(parsed.evalActors.riders[0].id)
          }
        }
        if (Array.isArray(parsed.liveOrders)) {
          setLiveOrders(parsed.liveOrders)
          if (parsed.mode === 'live' && parsed.liveOrders[0]) {
            setSelectedOrderId(parsed.liveOrders[0].id)
          }
        }
        if (parsed.mode === 'live' && (parsed.session || parsed.evalActors)) {
          setMode('live')
        }
      } catch {
        // Corrupted cache — start fresh.
      } finally {
        if (active) setHydrated(true)
      }
    })()
    return () => {
      active = false
    }
  }, [])

  // Persist changes back to AsyncStorage.
  useEffect(() => {
    if (!hydrated) return
    const payload: PersistedSlice = {
      session,
      evalActors,
      liveOrders: liveOrders.slice(0, 25),
      mode,
    }
    void AsyncStorage.setItem(STORAGE_KEY, JSON.stringify(payload)).catch(() => undefined)
  }, [hydrated, session, evalActors, liveOrders, mode])

  const refreshHealth = useCallback(async () => {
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
  }, [])

  const navigateDoc = useCallback((docId: DocId) => {
    setActiveDocId(docId)
    setActiveTab('docs')
  }, [])

  const upsertLiveOrder = useCallback((order: OrderResponse) => {
    setLiveOrders((prev) => {
      const idx = prev.findIndex((o) => o.id === order.id)
      if (idx === -1) return [order, ...prev]
      const copy = [...prev]
      copy[idx] = order
      return copy
    })
    setSelectedOrderId(order.id)
  }, [])

  const applyTrackingEvent = useCallback((ev: OrderTrackingEvent) => {
    setLiveOrders((prev) =>
      prev.map((o) => {
        if (o.id !== ev.order_id) return o
        return {
          ...o,
          status: ev.status,
          payment_status: ev.payment_status,
          rider_id: ev.rider_id ?? o.rider_id,
          eta_seconds: ev.eta_seconds ?? o.eta_seconds,
          eta_at: ev.eta_at ?? o.eta_at,
          rider_location:
            ev.rider_lat != null && ev.rider_lng != null
              ? {
                  lat: ev.rider_lat,
                  lng: ev.rider_lng,
                  last_seen_at: ev.timestamp,
                  online: ev.rider_online ?? true,
                }
              : o.rider_location,
          updated_at: ev.timestamp,
        }
      }),
    )
  }, [])

  const clearWorkspace = useCallback(() => {
    setSession(null)
    setEvalActors(null)
    setLiveOrders([])
    setMode('sample')
    setSelectedOrderId(SAMPLE_ORDERS[0].id)
    setSelectedRiderId(SAMPLE_RIDERS_INITIAL[0].id)
    void AsyncStorage.removeItem(STORAGE_KEY).catch(() => undefined)
  }, [])

  const tokenForOrderAccess = useCallback((): string | null => {
    if (session?.token) return session.token
    if (evalActors?.customers[0]?.token) return evalActors.customers[0].token
    if (evalActors?.restaurants[0]?.token) return evalActors.restaurants[0].token
    if (evalActors?.riders[0]?.token) return evalActors.riders[0].token
    return null
  }, [session, evalActors])

  const tokenForRestaurant = useCallback(
    (restaurantId: string): string | null => {
      if (session?.role === 'ADMIN' || session?.role === 'RESTAURANT') return session.token
      return (
        evalActors?.restaurants.find((r) => r.id === restaurantId)?.token ??
        evalActors?.restaurants[0]?.token ??
        null
      )
    },
    [session, evalActors],
  )

  const tokenForRider = useCallback(
    (riderId: string | null): string | null => {
      if (session?.role === 'ADMIN' || session?.role === 'RIDER') return session.token
      if (riderId) {
        const match = evalActors?.riders.find((r) => r.id === riderId)
        if (match) return match.token
      }
      return evalActors?.riders[0]?.token ?? null
    },
    [session, evalActors],
  )

  const activeOrders = useMemo(
    () => (mode === 'live' ? liveOrders : SAMPLE_ORDERS),
    [mode, liveOrders],
  )

  const value: AppStoreValue = useMemo(
    () => ({
      hydrated,
      activeTab,
      setActiveTab,
      activeDocId,
      setActiveDocId,
      navigateDoc,
      authModalOpen,
      setAuthModalOpen,
      mode,
      setMode,
      session,
      setSession,
      evalActors,
      setEvalActors,
      liveOrders,
      activeOrders,
      selectedOrderId,
      setSelectedOrderId,
      selectedRiderId,
      setSelectedRiderId,
      health,
      refreshHealth,
      upsertLiveOrder,
      applyTrackingEvent,
      clearWorkspace,
      tokenForOrderAccess,
      tokenForRestaurant,
      tokenForRider,
    }),
    [
      hydrated,
      activeTab,
      activeDocId,
      navigateDoc,
      authModalOpen,
      mode,
      session,
      evalActors,
      liveOrders,
      activeOrders,
      selectedOrderId,
      selectedRiderId,
      health,
      refreshHealth,
      upsertLiveOrder,
      applyTrackingEvent,
      clearWorkspace,
      tokenForOrderAccess,
      tokenForRestaurant,
      tokenForRider,
    ],
  )

  return <AppStoreContext.Provider value={value}>{children}</AppStoreContext.Provider>
}

export function useAppStore(): AppStoreValue {
  const ctx = useContext(AppStoreContext)
  if (!ctx) throw new Error('useAppStore must be used inside AppStoreProvider')
  return ctx
}
