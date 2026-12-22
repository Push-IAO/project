const REQUEST_TIMEOUT_MS = 10_000;

async function ping(url) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), REQUEST_TIMEOUT_MS);
  const start = Date.now();
  try {
    const res = await fetch(url, {
      method: "GET",
      headers: { "User-Agent": "tomato-keepalive-worker/1.0" },
      signal: controller.signal,
    });
    const elapsedMs = Date.now() - start;
    console.log(JSON.stringify({ event: "keepalive_ping", url, status: res.status, elapsed_ms: elapsedMs }));
    return { url, status: res.status, ok: res.ok, elapsed_ms: elapsedMs };
  } catch (err) {
    const elapsedMs = Date.now() - start;
    console.error(JSON.stringify({ event: "keepalive_error", url, error: err?.message || String(err), elapsed_ms: elapsedMs }));
    return { url, ok: false, error: err?.message || String(err), elapsed_ms: elapsedMs };
  } finally {
    clearTimeout(timer);
  }
}

export default {
  async scheduled(controller, env, ctx) {
    const healthUrl = env.HEALTH_URL;
    if (!healthUrl) {
      console.error(JSON.stringify({ event: "keepalive_misconfigured", error: "HEALTH_URL is not set" }));
      return;
    }

    const work = (async () => {
      // Single lightweight liveness probe by default (never wakes Neon or opens Redis pool connections).
      await ping(healthUrl);
      // Optional readiness probe only when explicitly configured for eval/demo windows.
      if (env.READY_URL) {
        await ping(env.READY_URL);
      }
    })();

    ctx.waitUntil(work);
  },

  async fetch(request, env) {
    return new Response(
      JSON.stringify({
        ok: Boolean(env.HEALTH_URL),
        cron: "*/10 * * * *",
        target: env.HEALTH_URL || null,
        mode: env.READY_URL ? "live+ready" : "live-only",
      }),
      {
        status: 200,
        headers: { "Content-Type": "application/json" },
      },
    );
  },
};
