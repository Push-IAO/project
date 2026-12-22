import type { OrderStatus } from './types'

export function shortId(id: string | null | undefined, length = 8): string {
  if (!id) return '—'
  if (id.startsWith('sample-')) return id.slice(7)
  return id.length > length ? `${id.slice(0, length)}…` : id
}

export function formatMoney(amount: number | null | undefined): string {
  if (amount == null || !Number.isFinite(amount)) return '$0.00'
  return `$${amount.toFixed(2)}`
}

export function formatEta(seconds: number | null | undefined): string {
  if (seconds == null || !Number.isFinite(seconds)) return '—'
  if (seconds <= 0) return 'Arriving'
  const mins = Math.floor(seconds / 60)
  const secs = Math.round(seconds % 60)
  if (mins === 0) return `${secs}s`
  return `${mins}m ${String(secs).padStart(2, '0')}s`
}

export function formatCoord(lat: number, lng: number): string {
  return `${lat.toFixed(4)}, ${lng.toFixed(4)}`
}

export function formatTimeAgo(iso: string | null | undefined): string {
  if (!iso) return '—'
  const diffSec = Math.max(0, Math.round((Date.now() - Date.parse(iso)) / 1000))
  if (diffSec < 5) return 'Just now'
  if (diffSec < 60) return `${diffSec}s ago`
  const mins = Math.floor(diffSec / 60)
  if (mins < 60) return `${mins}m ago`
  return `${Math.floor(mins / 60)}h ago`
}

export function formatClock(iso: string | null | undefined): string {
  if (!iso) return '—'
  try {
    return new Date(iso).toLocaleTimeString([], {
      hour: '2-digit',
      minute: '2-digit',
      second: '2-digit',
    })
  } catch {
    return '—'
  }
}

export const ORDER_STEPS: OrderStatus[] = [
  'PLACED',
  'ACCEPTED',
  'READY',
  'PICKED_UP',
  'DELIVERED',
]

export function statusLabel(status: OrderStatus): string {
  switch (status) {
    case 'PLACED':
      return 'Placed'
    case 'ACCEPTED':
      return 'Accepted'
    case 'READY':
      return 'Ready'
    case 'PICKED_UP':
      return 'Picked up'
    case 'DELIVERED':
      return 'Delivered'
    case 'CANCELLED':
      return 'Cancelled'
  }
}

export function delayLabel(code: string): string {
  return code
    .toLowerCase()
    .split('_')
    .map((part) => part.charAt(0).toUpperCase() + part.slice(1))
    .join(' ')
}

export function formatError(err: unknown): string {
  if (err && typeof err === 'object' && 'message' in err) {
    const e = err as { status?: number; code?: string; message: string; retryAfterSeconds?: number | null }
    const retry = e.retryAfterSeconds ? ` (retry in ${e.retryAfterSeconds}s)` : ''
    const code = e.code ? `${e.code}: ` : ''
    return `${code}${e.message}${retry}`
  }
  return 'Request failed. Check backend connectivity and try again.'
}

export function randomIdempotencyKey(prefix = 'ord'): string {
  const rand = typeof crypto !== 'undefined' && 'randomUUID' in crypto
    ? crypto.randomUUID().slice(0, 8)
    : Math.random().toString(36).slice(2, 10)
  return `${prefix}-${Date.now().toString(36)}-${rand}`
}
