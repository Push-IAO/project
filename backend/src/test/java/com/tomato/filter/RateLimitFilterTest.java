package com.tomato.filter;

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
}
