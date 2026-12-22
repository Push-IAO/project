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

export function formatMegabytes(bytes: number | null | undefined): string {
  if (bytes == null || !Number.isFinite(bytes) || bytes <= 0) return '0.0 MB'
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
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

export function randomIdempotencyKey(prefix = 'app'): string {
  const rand = Math.random().toString(36).slice(2, 10)
  return `${prefix}-${Date.now().toString(36)}-${rand}`
}

export function normalizeSemver(versionStr: string): string {
  const clean = versionStr.trim().replace(/^mobile-/, '').replace(/^[vV]/, '')
  const parts = clean
    .split(/[.-]/)
    .map((p) => Number.parseInt(p, 10))
    .filter((n) => Number.isFinite(n))
  if (parts.length === 0) return '1.0.0'
  const major = Math.max(1, parts[0] ?? 1)
  const minor = Math.max(0, parts[1] ?? 0)
  const patch = Math.max(0, parts[2] ?? 0)
  return `${major}.${minor}.${patch}`
}

export function isVersionNewer(remoteVersion: string, currentVersion: string): boolean {
  const rNorm = normalizeSemver(remoteVersion)
  const cNorm = normalizeSemver(currentVersion)
  if (rNorm === cNorm) return false
  const rParts = rNorm.split('.').map((n) => Number.parseInt(n, 10) || 0)
  const cParts = cNorm.split('.').map((n) => Number.parseInt(n, 10) || 0)
  const len = Math.max(rParts.length, cParts.length)
  for (let i = 0; i < len; i++) {
    const r = rParts[i] ?? 0
    const c = cParts[i] ?? 0
    if (r > c) return true
    if (r < c) return false
  }
  return false
}
