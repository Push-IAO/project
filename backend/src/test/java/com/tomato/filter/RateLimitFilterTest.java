package com.tomato.filter;

import com.tomato.config.TomatoConfig;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RateLimitFilterTest {

    @Test
    void exemptsHealthDocsWebhookEvalAndOfferPollingRoutes() {
        assertTrue(RateLimitFilter.isExempt(null));
        assertTrue(RateLimitFilter.isExempt("/q/health/live"));
        assertTrue(RateLimitFilter.isExempt("/q/openapi"));
        assertTrue(RateLimitFilter.isExempt("/docs"));
        assertTrue(RateLimitFilter.isExempt("/api/payments/webhook"));
        assertTrue(RateLimitFilter.isExempt("/api/eval/actors"));
        assertTrue(RateLimitFilter.isExempt("GET", "/api/riders/r1/offers"));
        assertTrue(RateLimitFilter.isExempt("POST", "/api/riders/r1/offers/o1/accept"));
        assertTrue(RateLimitFilter.isExempt("POST", "/api/riders/r1/offers/o1/decline"));
        assertFalse(RateLimitFilter.isExempt("POST", "/api/riders/r1/location"));
        assertFalse(RateLimitFilter.isExempt("/api/orders"));
        assertFalse(RateLimitFilter.isExempt("/api/auth/login"));
    }

    @Test
    void mapsRoutesToExpectedRateLimitBuckets() {
        assertEquals("auth", RateLimitFilter.resolveBucket("POST", "/api/auth/login"));
        assertEquals("orders", RateLimitFilter.resolveBucket("POST", "/api/orders"));
        assertEquals("default", RateLimitFilter.resolveBucket("GET", "/api/orders/123"));
        assertEquals("location", RateLimitFilter.resolveBucket("POST", "/api/riders/abc/location"));
        assertEquals("support", RateLimitFilter.resolveBucket("POST", "/api/support/ask"));
        assertEquals("default", RateLimitFilter.resolveBucket("GET", "/api/ops/surge"));
    }

    @Test
    void resolvesConfiguredBucketLimits() {
        RateLimitFilter filter = new RateLimitFilter();
        filter.config = new TomatoConfig() {
            @Override public JwtConfig jwt() { return null; }
            @Override public PaymentsConfig payments() { return null; }
            @Override public EvalConfig eval() { return null; }
            @Override public DispatchConfig dispatch() { return null; }
            @Override public BatchingConfig batching() { return null; }
            @Override public SurgeConfig surge() { return null; }
            @Override public AiConfig ai() { return null; }
            @Override
            public RateLimitConfig rateLimit() {
                return new RateLimitConfig() {
                    @Override public boolean enabled() { return true; }
                    @Override public int windowSeconds() { return 60; }
                    @Override public int authLimit() { return 20; }
                    @Override public int ordersLimit() { return 30; }
                    @Override public int locationLimit() { return 60; }
                    @Override public int supportLimit() { return 10; }
                    @Override public int defaultLimit() { return 300; }
                };
            }
        };
        assertEquals(20, filter.resolveLimit("auth"));
        assertEquals(30, filter.resolveLimit("orders"));
        assertEquals(60, filter.resolveLimit("location"));
        assertEquals(10, filter.resolveLimit("support"));
        assertEquals(300, filter.resolveLimit("default"));
    }
}
