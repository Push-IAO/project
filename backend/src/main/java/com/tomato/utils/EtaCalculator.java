package com.tomato.utils;

import com.tomato.entities.OrderStatus;

import java.time.Instant;

/**
 * O(1) Haversine distance and road-adjusted ETA estimation.
 */
public final class EtaCalculator {

    private static final double EARTH_RADIUS_KM = 6371.0088;

    private EtaCalculator() {
    }

    public record EtaEstimate(double distanceKm, long etaSeconds, Instant etaAt) {
    }

    public static double haversineKm(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double rLat1 = Math.toRadians(lat1);
        double rLat2 = Math.toRadians(lat2);

        double sinLat = Math.sin(dLat / 2.0);
        double sinLng = Math.sin(dLng / 2.0);
        double a = sinLat * sinLat + Math.cos(rLat1) * Math.cos(rLat2) * sinLng * sinLng;
        double c = 2.0 * Math.atan2(Math.sqrt(a), Math.sqrt(Math.max(0.0, 1.0 - a)));
        return EARTH_RADIUS_KM * c;
    }

    public static EtaEstimate estimateSingleLeg(
            double fromLat, double fromLng,
            double toLat, double toLng,
            double avgSpeedKmh, double roadFactor,
            Instant now
    ) {
        double straightKm = haversineKm(fromLat, fromLng, toLat, toLng);
        double roadKm = straightKm * roadFactor;
        long seconds = toSeconds(roadKm, avgSpeedKmh);
        return new EtaEstimate(round2(roadKm), seconds, now.plusSeconds(seconds));
    }

    public static EtaEstimate estimatePickupAndDropoff(
            double riderLat, double riderLng,
            double pickupLat, double pickupLng,
            double dropoffLat, double dropoffLng,
            double avgSpeedKmh, double roadFactor,
            Instant now
    ) {
        double totalStraightKm = haversineKm(riderLat, riderLng, pickupLat, pickupLng)
                + haversineKm(pickupLat, pickupLng, dropoffLat, dropoffLng);
        double roadKm = totalStraightKm * roadFactor;
        long seconds = toSeconds(roadKm, avgSpeedKmh);
        return new EtaEstimate(round2(roadKm), seconds, now.plusSeconds(seconds));
    }

    public static EtaEstimate forOrder(
            OrderStatus status,
            double riderLat, double riderLng,
            double pickupLat, double pickupLng,
            double dropoffLat, double dropoffLng,
            double avgSpeedKmh, double roadFactor,
            Instant now
    ) {
        if (status == OrderStatus.READY) {
            return estimatePickupAndDropoff(
                    riderLat, riderLng, pickupLat, pickupLng, dropoffLat, dropoffLng,
                    avgSpeedKmh, roadFactor, now
            );
        }
        if (status == OrderStatus.PICKED_UP) {
            return estimateSingleLeg(riderLat, riderLng, dropoffLat, dropoffLng, avgSpeedKmh, roadFactor, now);
        }
        return null;
    }

    private static long toSeconds(double roadKm, double avgSpeedKmh) {
        if (avgSpeedKmh <= 0.0 || roadKm <= 0.0) {
            return 0L;
        }
        return Math.max(1L, Math.round((roadKm / avgSpeedKmh) * 3600.0));
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
