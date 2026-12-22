# Tomato Dispatch — SolidJS Frontend

Live, responsive dispatch & order-tracking console built with **SolidJS 2.0.5**, **Tailwind CSS v4**, **Vite 8**, **TypeScript**, and bundled **Instrument Sans** (`OFL.txt`).

- **Live Site (GitHub Pages)**: https://push-iao.github.io/project/
- **Live Backend API**: https://tomato-backend-latest.onrender.com
- **Deployment Workflow**: [../.github/workflows/deploy-frontend.yml](../.github/workflows/deploy-frontend.yml)

## Features
- **Interactive City Dispatch Grid**: Custom warm parchment vector SVG map showing restaurants, pulsing riders with active/capacity pips, surge zones, and batched 2-order route arcs (`P1 → P2 → D1 → D2`).
- **Live Order Inspector**: Lifecycle progress rail (`PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED`), browser `EventSource` SSE updates (`?token=<jwt>`), role-gated transitions, and inline **AI Order Support** (`POST /api/support/ask`).
- **Idempotent Orders (`#/orders`)**: Explicit `Idempotency-Key` generator, **Replay Same Key** verifier, and copy-ready external signed-webhook `curl` snippet (zero secrets stored in browser JS).
- **Rider Console (`#/rider`)**: `5s` auto-ping stream, keyboard-friendly directional nudge pad, and live `30s` offer expiry countdown inbox with atomic accept/decline.
- **Ops & Surge (`#/ops`)**: Live geo-cell surge probe (`GET /api/ops/surge`) and filterable delay classification table (`GET /api/support/delays`).
- **Sample Preview & Eval Sandbox**: Starts immediately with a clearly labeled `Sample preview`, with one-click **Spawn Eval Sandbox** (`POST /api/eval/actors`) or JWT sign-in/register.

## Local Development

```powershell
cd frontend
npm install
npm run dev
```

## Production Build (GitHub Pages Subpath)

```powershell
$env:VITE_BASE_PATH='/project/'
$env:VITE_API_BASE_URL='https://tomato-backend-latest.onrender.com'
npm run build
```
