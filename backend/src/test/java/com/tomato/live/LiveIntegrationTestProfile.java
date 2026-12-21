package com.tomato.live;

import io.quarkus.test.junit.QuarkusTestProfile;

import java.util.HashMap;
import java.util.Map;

/**
 * Enables live Neon PostgreSQL, Docker Redis 8, dispatch worker, scheduler, eval hook,
 * and Gemini AI support for end-to-end integration tests tagged with @Tag("live").
 */
public class LiveIntegrationTestProfile implements QuarkusTestProfile {

    @Override
    public Map<String, String> getConfigOverrides() {
        Map<String, String> props = new HashMap<>();
        props.put("quarkus.datasource.active", "true");
        props.put("quarkus.flyway.migrate-at-start", "false");
        props.put("quarkus.scheduler.enabled", "true");
        props.put("quarkus.redis.hosts", envOr("REDIS_URL", "redis://localhost:6379"));
        props.put("tomato.eval.enabled", "true");
        props.put("tomato.payments.webhook-secret", envOr("PAYMENT_WEBHOOK_SECRET", "whsec_aiopen_r2_test"));
        props.put("tomato.jwt.secret", envOr("JWT_SECRET", "test-secret-key-must-be-at-least-32-bytes-long"));
        props.put("tomato.dispatch.worker-enabled", "true");
        props.put("tomato.dispatch.offer-ttl-seconds", "3");
        props.put("tomato.dispatch.rider-offline-seconds", "20");
        props.put("tomato.dispatch.radii-km", "3,6,10,20");
        return props;
    }

    @Override
    public String getConfigProfile() {
        return "test";
    }

    private static String envOr(String name, String fallback) {
        String val = System.getenv(name);
        return (val != null && !val.isBlank()) ? val : fallback;
    }
}
