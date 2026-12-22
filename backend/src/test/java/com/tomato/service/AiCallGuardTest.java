package com.tomato.service;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AiCallGuardTest {

    @Test
    void disabledGuardShortCircuitsImmediately() {
        AiCallGuard guard = new AiCallGuard();
        guard.configure(false, 2, 3, 60, () -> 1_000L);
        try (AiCallGuard.Permit p = guard.tryAcquire()) {
            assertFalse(p.allowed());
            assertEquals(AiCallGuard.Decision.DISABLED, p.decision());
        }
    }

    @Test
    void concurrencyLimitRejectsExtraCallsUntilReleased() {
        AiCallGuard guard = new AiCallGuard();
        guard.configure(true, 2, 3, 60, () -> 1_000L);

        AiCallGuard.Permit p1 = guard.tryAcquire();
        AiCallGuard.Permit p2 = guard.tryAcquire();
        AiCallGuard.Permit p3 = guard.tryAcquire();

        assertTrue(p1.allowed());
        assertTrue(p2.allowed());
        assertFalse(p3.allowed());
        assertEquals(AiCallGuard.Decision.BUSY, p3.decision());

        p1.close();
        try (AiCallGuard.Permit p4 = guard.tryAcquire()) {
            assertTrue(p4.allowed());
        }
        p2.close();
    }

    @Test
    void circuitOpensAfterThresholdAllowsSingleHalfOpenProbeAndRecovers() {
        AtomicLong clock = new AtomicLong(10_000L);
        AiCallGuard guard = new AiCallGuard();
        guard.configure(true, 4, 3, 30, clock::get);

        guard.recordFailure(new RuntimeException("timeout 1"));
        guard.recordFailure(new RuntimeException("timeout 2"));
        try (AiCallGuard.Permit stillClosed = guard.tryAcquire()) {
            assertTrue(stillClosed.allowed());
        }

        // 3rd failure opens circuit for 30s.
        guard.recordFailure(new RuntimeException("timeout 3"));
        try (AiCallGuard.Permit blocked = guard.tryAcquire()) {
            assertFalse(blocked.allowed());
            assertEquals(AiCallGuard.Decision.CIRCUIT_OPEN, blocked.decision());
        }

        // Advance past cooldown -> allows exactly one half-open probe.
        clock.addAndGet(30_001L);
        AiCallGuard.Permit probe = guard.tryAcquire();
        assertTrue(probe.allowed());
        assertTrue(probe.isProbe());

        try (AiCallGuard.Permit concurrentDuringProbe = guard.tryAcquire()) {
            assertFalse(concurrentDuringProbe.allowed());
            assertEquals(AiCallGuard.Decision.CIRCUIT_OPEN, concurrentDuringProbe.decision());
        }

        // Failed probe re-opens circuit for another 30s.
        guard.recordFailure(new RuntimeException("probe failed"));
        probe.close();
        try (AiCallGuard.Permit reopened = guard.tryAcquire()) {
            assertFalse(reopened.allowed());
            assertEquals(AiCallGuard.Decision.CIRCUIT_OPEN, reopened.decision());
        }

        // Next cooldown + successful probe closes circuit.
        clock.addAndGet(30_001L);
        try (AiCallGuard.Permit probe2 = guard.tryAcquire()) {
            assertTrue(probe2.allowed());
            guard.recordSuccess();
        }
        try (AiCallGuard.Permit healthy = guard.tryAcquire()) {
            assertTrue(healthy.allowed());
            assertFalse(healthy.isProbe());
        }
    }

    @Test
    void rateLimitOrQuotaErrorOpensCircuitImmediately() {
        AtomicLong clock = new AtomicLong(5_000L);
        AiCallGuard guard = new AiCallGuard();
        guard.configure(true, 4, 5, 60, clock::get);

        guard.recordFailure(new RuntimeException("HTTP 429 RESOURCE_EXHAUSTED: quota exceeded"));
        try (AiCallGuard.Permit blocked = guard.tryAcquire()) {
            assertFalse(blocked.allowed());
            assertEquals(AiCallGuard.Decision.CIRCUIT_OPEN, blocked.decision());
        }
    }
}
