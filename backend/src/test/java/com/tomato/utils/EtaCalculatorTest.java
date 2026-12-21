package com.tomato.utils;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EtaCalculatorTest {

    @Test
    void zeroDistanceOrZeroSpeedReturnsZeroEta() {
        Instant now = Instant.now();
        var zeroDist = EtaCalculator.estimateSingleLeg(12.9716, 77.5946, 12.9716, 77.5946, 25.0, 1.35, now);
        assertEquals(0.0, zeroDist.distanceKm());
        assertEquals(0L, zeroDist.etaSeconds());

        var zeroSpeed = EtaCalculator.estimateSingleLeg(12.9716, 77.5946, 12.9900, 77.6200, 0.0, 1.35, now);
        assertEquals(0L, zeroSpeed.etaSeconds());

        var zeroFactor = EtaCalculator.estimateSingleLeg(12.9716, 77.5946, 12.9900, 77.6200, 25.0, 0.0, now);
        assertEquals(0.0, zeroFactor.distanceKm());
        assertEquals(0L, zeroFactor.etaSeconds());
    }

    @Test
    void haversineAndMultiLegEtaAreAccurate() {
        // Bangalore -> Mysore straight-line is ~128 km.
        double km = EtaCalculator.haversineKm(12.9716, 77.5946, 12.2958, 76.6394);
        assertTrue(km > 120.0 && km < 135.0, "Unexpected distance: " + km);

        Instant now = Instant.now();
        var single = EtaCalculator.estimateSingleLeg(12.9716, 77.5946, 12.9900, 77.6200, 25.0, 1.35, now);
        var combo = EtaCalculator.estimatePickupAndDropoff(12.9600, 77.5800, 12.9716, 77.5946, 12.9900, 77.6200, 25.0, 1.35, now);
        assertTrue(combo.etaSeconds() > single.etaSeconds());
        assertEquals(now.plusSeconds(combo.etaSeconds()), combo.etaAt());
    }
}
