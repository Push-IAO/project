# Tomato Keep-Alive Worker (Cloudflare Workers)

Runs a **10-minute cron trigger** (`*/10 * * * *`) to prevent Render Free web services from spinning down after 15 minutes of inactivity.

## Idle-Safe Design
- By default, pings **only** `GET /q/health/live` once every 10 minutes with a 10s timeout and **no retries**.
- Does **not** open Postgres/Neon or Redis connections while idle, avoiding Neon Free compute-hour burn and Render Key Value's 50-connection limit.
- Optional `READY_URL` can be set temporarily before an automated evaluation/demo window if you also want `/q/health/ready` (Redis + DB) pre-warmed.

## Deploy
1. `HEALTH_URL` in [wrangler.toml](./wrangler.toml) is already configured to `https://tomato-backend-latest.onrender.com/q/health/live`.
2. Install and deploy:
   ```bash
   cd keepalive-worker
   npm install
   npx wrangler login
   npx wrangler deploy
   ```
3. Visit the deployed URL (`https://tomato-keepalive-worker.pushpakmjaiswal.workers.dev`) to confirm `{ "ok": true, "cron": "*/10 * * * *", "mode": "live-only" }`.

## Local Check
```bash
npm run check
npm run dev
```
Trigger the scheduled event locally in another terminal with `curl "http://127.0.0.1:8787/__scheduled?cron=*/10+*+*+*+*"`.
