package com.tomato.utils;

/**
 * O(1) geometric scorer deciding whether a new order (p2 -> d2) can be batched
 * efficiently onto a rider's existing active route (p1 -> d1).
 */
public final class RouteBatchingScorer {

    private RouteBatchingScorer() {
    }

    public record RouteLeg(double pickupLat, double pickupLng, double dropoffLat, double dropoffLng) {
    }

    public record BatchEvaluation(
            boolean compatible,
            double detourKm,
            double detourMinutes,
            String stopSequence
    ) {
    }

    public static BatchEvaluation evaluate(
            double riderLat,
            double riderLng,
            RouteLeg active,
            RouteLeg candidate,
            double maxPickupDetourKm,
            double maxDropoffDetourKm,
            double minBearingCosine,
            double maxDetourMinutes,
            double avgSpeedKmh,
            double roadFactor
    ) {
        double pickupGapKm = EtaCalculator.haversineKm(active.pickupLat(), active.pickupLng(), candidate.pickupLat(), candidate.pickupLng());
        double dropoffGapKm = EtaCalculator.haversineKm(active.dropoffLat(), active.dropoffLng(), candidate.dropoffLat(), candidate.dropoffLng());
        double bearingCosine = vectorCosine(
                active.dropoffLat() - active.pickupLat(), active.dropoffLng() - active.pickupLng(),
                candidate.dropoffLat() - candidate.pickupLat(), candidate.dropoffLng() - candidate.pickupLng()
        );

        // Compare both stop orderings (P1->P2->D1->D2 vs P1->P2->D2->D1) from rider's current position.
        double optA = EtaCalculator.haversineKm(riderLat, riderLng, active.pickupLat(), active.pickupLng())
                + pickupGapKm
                + EtaCalculator.haversineKm(candidate.pickupLat(), candidate.pickupLng(), active.dropoffLat(), active.dropoffLng())
                + dropoffGapKm;
        double optB = EtaCalculator.haversineKm(riderLat, riderLng, active.pickupLat(), active.pickupLng())
                + pickupGapKm
                + EtaCalculator.haversineKm(candidate.pickupLat(), candidate.pickupLng(), candidate.dropoffLat(), candidate.dropoffLng())
                + dropoffGapKm;

        boolean orderBFirst = optB < optA;
        double bestBatchedKm = Math.min(optA, optB) * roadFactor;
        String stopSeq = orderBFirst ? "P1->P2->D2->D1" : "P1->P2->D1->D2";

        // Added detour relative to completing active order directly from rider's current position.
        double soloActiveKm = (EtaCalculator.haversineKm(riderLat, riderLng, active.pickupLat(), active.pickupLng())
                + EtaCalculator.haversineKm(active.pickupLat(), active.pickupLng(), active.dropoffLat(), active.dropoffLng())) * roadFactor;
        double detourKm = round2(Math.max(0.0, bestBatchedKm - soloActiveKm));
        double detourMin = avgSpeedKmh > 0.0 ? round2((detourKm / avgSpeedKmh) * 60.0) : 0.0;

        boolean pickupOk = pickupGapKm <= maxPickupDetourKm;
        boolean dropoffOk = dropoffGapKm <= maxDropoffDetourKm || bearingCosine >= minBearingCosine;
        boolean timeOk = detourMin <= maxDetourMinutes;
        boolean compatible = pickupOk && dropoffOk && timeOk;

        return new BatchEvaluation(compatible, detourKm, detourMin, stopSeq);
    }

    static double vectorCosine(double ax, double ay, double bx, double by) {
        double magA = Math.hypot(ax, ay);
        double magB = Math.hypot(bx, by);
        if (magA < 1e-9 || magB < 1e-9) {
            return 1.0;
        }
        return (ax * bx + ay * by) / (magA * magB);
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
