export type Role = 'CUSTOMER' | 'RESTAURANT' | 'RIDER' | 'ADMIN'

export type OrderStatus =
  | 'PLACED'
  | 'ACCEPTED'
  | 'READY'
  | 'PICKED_UP'
  | 'DELIVERED'
  | 'CANCELLED'

export type PaymentStatus = 'PENDING' | 'SUCCEEDED' | 'FAILED'

export type OfferStatus = 'PENDING' | 'ACCEPTED' | 'DECLINED' | 'EXPIRED' | 'CANCELLED'

export type DelayReason =
  | 'ON_TIME'
  | 'RESTAURANT_PREP_DELAY'
  | 'DISPATCH_NO_RIDER'
  | 'DISPATCH_RETRY_DELAY'
  | 'RIDER_PICKUP_DELAY'
  | 'RIDER_STALLED'
  | 'TRAFFIC_OR_TRANSIT_DELAY'
  | 'PAYMENT_PENDING'
  | 'CANCELLED'

export type TabKey = 'dispatch' | 'orders' | 'rider' | 'ops' | 'docs'

export interface ApiErrorResponse {
  code: string
  message: string
  status: number
  request_id?: string
  timestamp?: string
  details?: string[]
}

export interface AuthResponse {
  id: string
  email: string
  display_name: string
  role: Role
  token: string
}

export interface EvalRider {
  id: string
  token: string
  capacity: number
}

export interface EvalActor {
  id: string
  token: string
}

export interface EvalActorsResponse {
  riders: EvalRider[]
  restaurants: EvalActor[]
  customers: EvalActor[]
}

export interface OrderItemRequest {
  name: string
  quantity: number
  unit_price: number
}

export interface CreateOrderRequest {
  restaurant_id: string
  dropoff_lat: number
  dropoff_lng: number
  pickup_lat?: number
  pickup_lng?: number
  items: OrderItemRequest[]
}

export interface OrderItemResponse {
  id: string
  name: string
  quantity: number
  unit_price: number
  line_total: number
}

export interface LivePoint {
  lat: number
  lng: number
  last_seen_at: string
  online: boolean
}

export interface OrderResponse {
  id: string
  status: OrderStatus
  total: number
  payment_status: PaymentStatus
  customer_id: string
  restaurant_id: string
  rider_id: string | null
  batch_group_id: string | null
  surge_multiplier: number
  pickup_lat: number
  pickup_lng: number
  dropoff_lat: number
  dropoff_lng: number
  items: OrderItemResponse[]
  rider_location: LivePoint | null
  eta_seconds: number | null
  eta_at: string | null
  cancel_reason: string | null
  placed_at: string
  paid_at: string | null
  accepted_at: string | null
  ready_at: string | null
  assigned_at: string | null
  picked_up_at: string | null
  delivered_at: string | null
  cancelled_at: string | null
  updated_at: string
}

export interface OrderTrackingEvent {
  event: string
  order_id: string
  status: OrderStatus
  payment_status: PaymentStatus
  rider_id: string | null
  rider_lat: number | null
  rider_lng: number | null
  rider_online: boolean | null
  eta_seconds: number | null
  eta_at: string | null
  timestamp: string
}

export interface RiderLocationResponse {
  rider_id: string
  status: string
  lat: number
  lng: number
  last_seen_at: string
  active_orders: number
}

export interface RiderOfferItem {
  offer_id: string
  order_id: string
  status: OfferStatus
  distance_km: number
  expires_at: string
  batch_group_id: string | null
  route_detour_km: number
  surge_multiplier: number
  is_batched: boolean
}

export interface RiderOffersResponse {
  offers: RiderOfferItem[]
}

export interface AcceptOfferResponse {
  offer_id: string
  order_id: string
  rider_id: string
  status: string
  active_orders: number
  eta_seconds: number | null
  eta_at: string | null
  batch_group_id: string | null
  route_detour_km: number
  surge_multiplier: number
}

export interface DeclineOfferResponse {
  offer_id: string
  order_id: string
  status: OfferStatus
}

export interface SurgeSnapshotResponse {
  cell_key: string
  lat: number
  lng: number
  ready_demand: number
  available_riders: number
  demand_supply_ratio: number
  surge_multiplier: number
  computed_at: string
}

export interface SupportAskResponse {
  order_id: string
  answer: string
  status: OrderStatus
  payment_status: PaymentStatus
  eta_seconds: number | null
  eta_at: string | null
  delay_reason: DelayReason
  delay_explanation: string
  tools_used: string[]
  ai_fallback: boolean
}

export interface DelayClassificationResponse {
  order_id: string
  reason_code: DelayReason
  explanation: string
  minutes_delayed: number
  classified_at: string
}

export interface HealthPayload {
  status: string
  checks?: Array<{
    name: string
    status: string
    data?: Record<string, string>
  }>
}

export interface SampleRiderPin {
  id: string
  label: string
  lat: number
  lng: number
  heading: number
  activeOrders: number
  capacity: number
  online: boolean
  route?: Array<[number, number]>
  progress: number
  speed: number
}

export interface SampleRestaurantPin {
  id: string
  name: string
  lat: number
  lng: number
}

export interface SampleSurgeZone {
  cell_key: string
  lat: number
  lng: number
  multiplier: number
  demand: number
  riders: number
}

export interface AppReleaseInfo {
  tagName: string
  versionName: string
  releaseTitle: string
  releaseNotes: string
  publishedAt: string
  apkDownloadUrl: string
  apkSizeBytes: number | null
  releasePageUrl: string
  isNewer: boolean
}
