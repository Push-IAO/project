package com.tomato.utils;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EtaCalculatorTest {

    @Test
    void zeroDistanceReturnsZeroEta() {
        Instant now = Instant.now();
        var est = EtaCalculator.estimateSingleLeg(12.9716, 77.5946, 12.9716, 77.5946, 25.0, 1.35, now);
        assertEquals(0.0, est.distanceKm());
        assertEquals(0L, est.etaSeconds());
    }

    @Test
    void pickupPlusDropoffIsGreaterThanSingleLeg() {
        Instant now = Instant.now();
        var single = EtaCalculator.estimateSingleLeg(12.9716, 77.5946, 12.9900, 77.6200, 25.0, 1.35, now);
        var combo = EtaCalculator.estimatePickupAndDropoff(12.9600, 77.5800, 12.9716, 77.5946, 12.9900, 77.6200, 25.0, 1.35, now);

        assertTrue(single.distanceKm() > 2.0);
        assertTrue(single.etaSeconds() > 200);
        assertTrue(combo.etaSeconds() > single.etaSeconds());
        assertEquals(now.plusSeconds(combo.etaSeconds()), combo.etaAt());
    }
}
