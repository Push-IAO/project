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
  import.meta.env.VITE_API_BASE_URL || 'https://tomato-backend-latest.onrender.com'
).replace(/\/+$/, '')

export class ApiClientError extends Error {
  status: number
  code: string
  retryAfterSeconds: number | null
  requestId?: string

  constructor(
    status: number,
    code: string,
    message: string,
    retryAfterSeconds: number | null = null,
    requestId?: string,
  ) {
    super(message)
    this.status = status
    this.code = code
    this.retryAfterSeconds = retryAfterSeconds
    this.requestId = requestId
  }
}

export interface FetchResult<T> {
  data: T
  headers: Headers
  status: number
  elapsedMs: number
}

async function apiFetch<T>(
  path: string,
  options: RequestInit = {},
  token?: string | null,
): Promise<FetchResult<T>> {
  const headers = new Headers(options.headers)
  if (options.body && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json')
  }
  if (token) {
    headers.set('Authorization', `Bearer ${token}`)
  }

  const started = performance.now()
  const response = await fetch(`${API_BASE_URL}${path}`, {
    ...options,
    headers,
  })
  const elapsedMs = Math.round(performance.now() - started)

  if (!response.ok) {
    const retryAfterRaw = response.headers.get('Retry-After')
    const retryAfterSeconds = retryAfterRaw ? Number.parseInt(retryAfterRaw, 10) : null
    let code = `HTTP_${response.status}`
    let message = response.statusText || 'Request failed'
    let requestId: string | undefined

    try {
      const payload = (await response.json()) as Partial<ApiErrorResponse>
      if (payload.code) code = payload.code
      if (payload.message) message = payload.message
      if (payload.request_id) requestId = payload.request_id
    } catch {
      // Keep fallback message when error body is not JSON.
    }

    throw new ApiClientError(
      response.status,
      code,
      message,
      Number.isFinite(retryAfterSeconds) ? retryAfterSeconds : null,
      requestId,
    )
  }

  const data = (await response.json()) as T
  return { data, headers: response.headers, status: response.status, elapsedMs }
}

export function checkHealthLive() {
  return apiFetch<HealthPayload>('/q/health/live')
}

export function checkHealthReady() {
  return apiFetch<HealthPayload>('/q/health/ready')
}

export function login(email: string, password: string) {
  return apiFetch<AuthResponse>('/api/auth/login', {
    method: 'POST',
    body: JSON.stringify({ email, password }),
  })
}

export function register(
  email: string,
  password: string,
  displayName: string,
  role: Role,
  extra?: { restaurant_name?: string; lat?: number; lng?: number; capacity?: number },
) {
  return apiFetch<AuthResponse>('/api/auth/register', {
    method: 'POST',
    body: JSON.stringify({
      email,
      password,
      display_name: displayName,
      role,
      ...extra,
    }),
  })
}

export function spawnEvalActors(input: {
  riders: number
  restaurants: number
  customers: number
  near: { lat: number; lng: number }
  rider_capacity: number
}) {
  return apiFetch<EvalActorsResponse>('/api/eval/actors', {
    method: 'POST',
    body: JSON.stringify(input),
  })
}

export async function createOrder(
  req: CreateOrderRequest,
  idempotencyKey: string,
  token: string,
): Promise<{ order: OrderResponse; replayed: boolean; status: number; elapsedMs: number }> {
  const result = await apiFetch<OrderResponse>(
    '/api/orders',
    {
      method: 'POST',
      headers: { 'Idempotency-Key': idempotencyKey },
      body: JSON.stringify(req),
    },
    token,
  )
  const replayed = result.headers.get('Idempotency-Replayed') === 'true' || result.status === 200
  return { order: result.data, replayed, status: result.status, elapsedMs: result.elapsedMs }
}

export function getOrder(orderId: string, token: string) {
  return apiFetch<OrderResponse>(`/api/orders/${orderId}`, {}, token)
}

export function updateOrderStatus(
  orderId: string,
  status: OrderStatus,
  token: string,
  reason?: string,
) {
  return apiFetch<OrderResponse>(
    `/api/orders/${orderId}/status`,
    {
      method: 'POST',
      body: JSON.stringify({ status, reason: reason || undefined }),
    },
    token,
  )
}

export function pingRiderLocation(
  riderId: string,
  payload: { lat: number; lng: number; heading?: number; speed_kmh?: number },
  token: string,
) {
  return apiFetch<RiderLocationResponse>(
    `/api/riders/${riderId}/location`,
    {
      method: 'POST',
      body: JSON.stringify(payload),
    },
    token,
  )
}

export function getRiderOffers(riderId: string, token: string) {
  return apiFetch<RiderOffersResponse>(`/api/riders/${riderId}/offers`, {}, token)
}

export function acceptOffer(riderId: string, offerId: string, token: string) {
  return apiFetch<AcceptOfferResponse>(
    `/api/riders/${riderId}/offers/${offerId}/accept`,
    { method: 'POST' },
    token,
  )
}

export function declineOffer(riderId: string, offerId: string, token: string) {
  return apiFetch<DeclineOfferResponse>(
    `/api/riders/${riderId}/offers/${offerId}/decline`,
    { method: 'POST' },
    token,
  )
}

export function askSupport(orderId: string, question: string, token: string) {
  return apiFetch<SupportAskResponse>(
    '/api/support/ask',
    {
      method: 'POST',
      body: JSON.stringify({ order_id: orderId, question }),
    },
    token,
  )
}

export function getDelays(token: string, limit = 50) {
  return apiFetch<DelayClassificationResponse[]>(`/api/support/delays?limit=${limit}`, {}, token)
}

export function getSurge(lat: number, lng: number, token: string) {
  return apiFetch<SurgeSnapshotResponse>(`/api/ops/surge?lat=${lat}&lng=${lng}`, {}, token)
}

export type SseConnectionState = 'idle' | 'connecting' | 'open' | 'reconnecting' | 'closed' | 'error'

export function connectOrderStream(
  orderId: string,
  token: string,
  onEvent: (event: OrderTrackingEvent) => void,
  onState: (state: SseConnectionState) => void,
): () => void {
  onState('connecting')
  const url = `${API_BASE_URL}/api/orders/${encodeURIComponent(orderId)}/track?token=${encodeURIComponent(token)}`
  const source = new EventSource(url)

  const handlePayload = (eventType: string) => (ev: MessageEvent) => {
    try {
      const parsed = JSON.parse(ev.data) as OrderTrackingEvent
      onEvent({ ...parsed, event: parsed.event || eventType })
      if (parsed.status === 'DELIVERED' || parsed.status === 'CANCELLED') {
        onState('closed')
        source.close()
      }
    } catch {
      // Ignore non-JSON comments/keepalives.
    }
  }

  source.onopen = () => onState('open')
  source.addEventListener('snapshot', handlePayload('snapshot'))
  source.addEventListener('status', handlePayload('status'))
  source.addEventListener('location', handlePayload('location'))
  source.onerror = () => {
    if (source.readyState === EventSource.CLOSED) {
      onState('closed')
    } else {
      onState('reconnecting')
    }
  }

  return () => {
    source.close()
    onState('closed')
  }
}
