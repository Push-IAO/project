import type {
  AcceptOfferResponse,
  ApiErrorResponse,
  AuthResponse,
  CreateOrderRequest,
  DeclineOfferResponse,
  DelayClassificationResponse,
  EvalActorsResponse,
  HealthPayload,
  OrderResponse,
  OrderStatus,
  OrderTrackingEvent,
  RiderLocationResponse,
  RiderOffersResponse,
  Role,
  SupportAskResponse,
  SurgeSnapshotResponse,
} from './types'

export const API_BASE_URL = (
  process.env.EXPO_PUBLIC_API_BASE_URL || 'https://tomato-backend-latest.onrender.com'
).replace(/\/$/, '')

export class ApiClientError extends Error {
  status: number
  code: string
  requestId?: string
  retryAfterSeconds: number | null

  constructor(payload: ApiErrorResponse, retryAfterSeconds: number | null = null) {
    super(payload.message || `HTTP ${payload.status}`)
    this.name = 'ApiClientError'
    this.status = payload.status
    this.code = payload.code || 'HTTP_ERROR'
    this.requestId = payload.request_id
    this.retryAfterSeconds = retryAfterSeconds
  }
}

export interface ApiResult<T> {
  data: T
  status: number
  headers: Headers
  elapsedMs: number
}

async function request<T>(
  path: string,
  options: {
    method?: string
    body?: unknown
    token?: string | null
    headers?: Record<string, string>
  } = {},
): Promise<ApiResult<T>> {
  const started = Date.now()
  const headers: Record<string, string> = {
    Accept: 'application/json',
    ...options.headers,
  }
  if (options.body !== undefined) {
    headers['Content-Type'] = 'application/json'
  }
  if (options.token) {
    headers.Authorization = `Bearer ${options.token}`
  }

  const res = await fetch(`${API_BASE_URL}${path}`, {
    method: options.method ?? 'GET',
    headers,
    body: options.body !== undefined ? JSON.stringify(options.body) : undefined,
  })
  const elapsedMs = Math.round(Date.now() - started)

  if (!res.ok) {
    const retryAfterRaw = res.headers.get('Retry-After')
    const retryAfterSeconds = retryAfterRaw ? Number.parseInt(retryAfterRaw, 10) : null
    let payload: ApiErrorResponse = {
      code: `HTTP_${res.status}`,
      message: res.statusText || 'Request failed',
      status: res.status,
    }
    try {
      const parsed = (await res.json()) as Partial<ApiErrorResponse>
      payload = {
        code: parsed.code ?? payload.code,
        message: parsed.message ?? payload.message,
        status: parsed.status ?? res.status,
        request_id: parsed.request_id,
        timestamp: parsed.timestamp,
        details: parsed.details,
      }
    } catch {
      // Non-JSON error body
    }
    throw new ApiClientError(payload, Number.isFinite(retryAfterSeconds) ? retryAfterSeconds : null)
  }

  const data = (await res.json()) as T
  return { data, status: res.status, headers: res.headers, elapsedMs }
}

export function checkHealthLive(): Promise<ApiResult<HealthPayload>> {
  return request<HealthPayload>('/q/health/live')
}

export function checkHealthReady(): Promise<ApiResult<HealthPayload>> {
  return request<HealthPayload>('/q/health/ready')
}

export function registerActor(body: {
  email: string
  password: string
  display_name: string
  role: Role
  vehicle_capacity?: number
}): Promise<ApiResult<AuthResponse>> {
  return request<AuthResponse>('/api/auth/register', { method: 'POST', body })
}

export function loginActor(email: string, password: string): Promise<ApiResult<AuthResponse>> {
  return request<AuthResponse>('/api/auth/login', {
    method: 'POST',
    body: { email, password },
  })
}

export function spawnEvalActors(body: {
  riders: number
  restaurants: number
  customers: number
  near: { lat: number; lng: number }
  rider_capacity: number
}): Promise<ApiResult<EvalActorsResponse>> {
  return request<EvalActorsResponse>('/api/eval/actors', { method: 'POST', body })
}

export async function createOrder(
  body: CreateOrderRequest,
  idempotencyKey: string,
  token: string,
): Promise<{ order: OrderResponse; replayed: boolean; status: number; elapsedMs: number }> {
  const res = await request<OrderResponse>('/api/orders', {
    method: 'POST',
    body,
    token,
    headers: { 'Idempotency-Key': idempotencyKey },
  })
  const replayed = res.headers.get('Idempotency-Replayed') === 'true'
  return { order: res.data, replayed, status: res.status, elapsedMs: res.elapsedMs }
}

export function getOrder(orderId: string, token: string): Promise<ApiResult<OrderResponse>> {
  return request<OrderResponse>(`/api/orders/${encodeURIComponent(orderId)}`, { token })
}

export function updateOrderStatus(
  orderId: string,
  status: OrderStatus,
  token: string,
  cancelReason?: string,
): Promise<ApiResult<OrderResponse>> {
  return request<OrderResponse>(`/api/orders/${encodeURIComponent(orderId)}/status`, {
    method: 'POST',
    token,
    body: { status, ...(cancelReason ? { cancel_reason: cancelReason } : {}) },
  })
}

export function pingRiderLocation(
  riderId: string,
  coords: { lat: number; lng: number; speed_kmh?: number },
  token: string,
): Promise<ApiResult<RiderLocationResponse>> {
  return request<RiderLocationResponse>(`/api/riders/${encodeURIComponent(riderId)}/location`, {
    method: 'POST',
    token,
    body: coords,
  })
}

export function getRiderOffers(
  riderId: string,
  token: string,
): Promise<ApiResult<RiderOffersResponse>> {
  return request<RiderOffersResponse>(`/api/riders/${encodeURIComponent(riderId)}/offers`, {
    token,
  })
}

export function acceptOffer(
  riderId: string,
  offerId: string,
  token: string,
): Promise<ApiResult<AcceptOfferResponse>> {
  return request<AcceptOfferResponse>(
    `/api/riders/${encodeURIComponent(riderId)}/offers/${encodeURIComponent(offerId)}/accept`,
    { method: 'POST', token },
  )
}

export function declineOffer(
  riderId: string,
  offerId: string,
  token: string,
): Promise<ApiResult<DeclineOfferResponse>> {
  return request<DeclineOfferResponse>(
    `/api/riders/${encodeURIComponent(riderId)}/offers/${encodeURIComponent(offerId)}/decline`,
    { method: 'POST', token },
  )
}

export function askSupport(
  orderId: string,
  question: string,
  token: string,
): Promise<ApiResult<SupportAskResponse>> {
  return request<SupportAskResponse>('/api/support/ask', {
    method: 'POST',
    token,
    body: { order_id: orderId, question },
  })
}

export function getSurge(
  lat: number,
  lng: number,
  token: string,
): Promise<ApiResult<SurgeSnapshotResponse>> {
  return request<SurgeSnapshotResponse>(
    `/api/ops/surge?lat=${encodeURIComponent(lat)}&lng=${encodeURIComponent(lng)}`,
    { token },
  )
}

export function getDelays(
  token: string,
  limit = 50,
): Promise<ApiResult<DelayClassificationResponse[]>> {
  return request<DelayClassificationResponse[]>(`/api/support/delays?limit=${limit}`, { token })
}

export type SseConnectionState = 'idle' | 'connecting' | 'open' | 'reconnecting' | 'polling' | 'closed' | 'error'

/**
 * React Native has no native EventSource. Attempts streaming fetch SSE first
 * and seamlessly falls back to 3-second polling if ReadableStream is unavailable.
 */
export function connectOrderStream(
  orderId: string,
  token: string,
  onEvent: (event: OrderTrackingEvent) => void,
  onState: (state: SseConnectionState) => void,
): () => void {
  let stopped = false
  let pollTimer: ReturnType<typeof setInterval> | null = null
  const controller = new AbortController()

  function startPollingFallback() {
    if (stopped || pollTimer != null) return
    onState('polling')
    const tick = async () => {
      if (stopped) return
      try {
        const res = await getOrder(orderId, token)
        const o = res.data
        onEvent({
          event: 'poll',
          order_id: o.id,
          status: o.status,
          payment_status: o.payment_status,
          rider_id: o.rider_id,
          rider_lat: o.rider_location?.lat ?? null,
          rider_lng: o.rider_location?.lng ?? null,
          rider_online: o.rider_location?.online ?? null,
          eta_seconds: o.eta_seconds,
          eta_at: o.eta_at,
          timestamp: o.updated_at,
        })
        if (o.status === 'DELIVERED' || o.status === 'CANCELLED') {
          stopped = true
          if (pollTimer != null) clearInterval(pollTimer)
          onState('closed')
        }
      } catch {
        // Keep polling gently on transient failure.
      }
    }
    void tick()
    pollTimer = setInterval(() => void tick(), 3000)
  }

  onState('connecting')
  const url = `${API_BASE_URL}/api/orders/${encodeURIComponent(orderId)}/track?token=${encodeURIComponent(token)}`

  void (async () => {
    try {
      const res = await fetch(url, {
        headers: { Accept: 'text/event-stream' },
        signal: controller.signal,
      })
      if (!res.ok || !res.body || typeof res.body.getReader !== 'function') {
        startPollingFallback()
        return
      }
      onState('open')
      const reader = res.body.getReader()
      const decoder = new TextDecoder()
      let buffer = ''

      while (!stopped) {
        const { value, done } = await reader.read()
        if (done) break
        buffer += decoder.decode(value, { stream: true })
        const frames = buffer.split(/\r?\n\r?\n/)
        buffer = frames.pop() ?? ''

        for (const frame of frames) {
          const dataLines = frame
            .split(/\r?\n/)
            .filter((l) => l.startsWith('data:'))
            .map((l) => l.slice(5).trim())
          if (dataLines.length === 0) continue
          try {
            const payload = JSON.parse(dataLines.join('\n')) as OrderTrackingEvent
            onEvent(payload)
            if (payload.status === 'DELIVERED' || payload.status === 'CANCELLED') {
              stopped = true
              onState('closed')
              return
            }
          } catch {
            // Ignore malformed keep-alive comments.
          }
        }
      }
      if (!stopped) startPollingFallback()
    } catch {
      if (!stopped) startPollingFallback()
    }
  })()

  return () => {
    stopped = true
    controller.abort()
    if (pollTimer != null) clearInterval(pollTimer)
  }
}
