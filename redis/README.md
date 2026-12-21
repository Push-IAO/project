# Tomato Redis Service

Standalone Redis Docker service configured for deployment on Render (and local development).

## Environment Variables
- `PORT` (optional, default `6379`): Listening port.
- `REDIS_PASSWORD` (optional, recommended in production): Password enforced via `--requirepass`.

## Planned Keyspaces
- `riders:geo` — GEO index for nearest-rider queries
- `riders:last_seen` — Sorted set for 60s offline detection
- `rider:meta:{id}` — Hash for rider state/load metadata
- `dispatch:stream` — Stream for async dispatch jobs
- `offers:expiry` — Sorted set for 30s offer timeout tracking
- `order:track:{orderId}` — Pub/Sub channel for live SSE tracking
