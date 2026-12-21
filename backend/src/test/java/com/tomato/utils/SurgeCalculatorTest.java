package com.tomato.utils;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SurgeCalculatorTest {

    @Test
    void cellKeyIsDeterministicAndGroupsNearbyPoints() {
        String c1 = SurgeCalculator.cellKey(12.9716, 77.5946, 0.025);
        String c2 = SurgeCalculator.cellKey(12.9720, 77.5950, 0.025);
        assertEquals(c1, c2);
    }

    @Test
    void computesAllSurgeTiersAndRespectsZeroRidersAndCap() {
        assertEquals(new BigDecimal("1.00"), SurgeCalculator.computeMultiplier(0, 0, 2.0));
        assertEquals(new BigDecimal("1.00"), SurgeCalculator.computeMultiplier(2, 2, 2.0));
        assertEquals(new BigDecimal("1.25"), SurgeCalculator.computeMultiplier(2, 1, 2.0));
        assertEquals(new BigDecimal("1.50"), SurgeCalculator.computeMultiplier(3, 1, 2.0));
        assertEquals(new BigDecimal("2.00"), SurgeCalculator.computeMultiplier(5, 1, 2.0));
        // Zero available riders safely divides by 1.
        assertEquals(new BigDecimal("2.00"), SurgeCalculator.computeMultiplier(4, 0, 2.0));
        // Respects lower configured max cap.
        assertEquals(new BigDecimal("1.50"), SurgeCalculator.computeMultiplier(10, 1, 1.5));
    }

    @Test
    void boostsCompatibleBatchingUnderSurge() {
        double soloScore = SurgeCalculator.effectiveCandidateScore(1.5, false, 0.0, new BigDecimal("1.50"), 0.6);
        double surgeBatchScore = SurgeCalculator.effectiveCandidateScore(1.5, true, 0.4, new BigDecimal("1.50"), 0.6);
        double normalBatchScore = SurgeCalculator.effectiveCandidateScore(1.5, true, 0.4, new BigDecimal("1.00"), 0.6);

        assertTrue(surgeBatchScore < soloScore, "Under surge, compatible batching should beat solo score");
        assertTrue(normalBatchScore > soloScore, "Under normal demand, idle solo rider should beat busy batch rider");
    }
}
