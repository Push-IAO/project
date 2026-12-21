package com.tomato.utils;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * O(1) geo-cell quantization and demand/supply surge multiplier calculation.
 */
public final class SurgeCalculator {

    private SurgeCalculator() {
    }

    public static String cellKey(double lat, double lng, double cellSizeDegrees) {
        double size = cellSizeDegrees > 0.0 ? cellSizeDegrees : 0.025;
        long latIdx = (long) Math.floor(lat / size);
        long lngIdx = (long) Math.floor(lng / size);
        return latIdx + ":" + lngIdx;
    }

    public static double demandSupplyRatio(long activeReadyOrders, long availableRiders) {
        if (activeReadyOrders <= 0) {
            return 0.0;
        }
        return (double) activeReadyOrders / Math.max(1L, availableRiders);
    }

    public static BigDecimal computeMultiplier(long activeReadyOrders, long availableRiders, double maxMultiplier) {
        double ratio = demandSupplyRatio(activeReadyOrders, availableRiders);
        double raw;
        if (ratio <= 1.0) {
            raw = 1.0;
        } else if (ratio <= 2.0) {
            raw = 1.25;
        } else if (ratio <= 3.5) {
            raw = 1.5;
        } else {
            raw = 2.0;
        }
        double capped = Math.max(1.0, Math.min(raw, maxMultiplier));
        return BigDecimal.valueOf(capped).setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * Lower score wins. Under surge (>= 1.25x), compatible route-batched riders receive a score
     * discount so the fleet doubles throughput instead of letting orders pile up.
     */
    public static double effectiveCandidateScore(
            double distanceKm,
            boolean compatibleBatch,
            double detourKm,
            BigDecimal surgeMultiplier,
            double batchBoostFactor
    ) {
        if (!compatibleBatch) {
            return distanceKm;
        }
        double surge = surgeMultiplier != null ? surgeMultiplier.doubleValue() : 1.0;
        double base = distanceKm + (detourKm * 0.5);
        if (surge >= 1.25) {
            return Math.max(0.0, base - (batchBoostFactor * (surge - 1.0) * 4.0));
        }
        return base + 0.5;
    }
}
