package com.tomato.utils;

import com.tomato.entities.OrderStatus;
import com.tomato.utils.RouteBatchingScorer.RouteLeg;

import java.util.Optional;

/**
 * Encodes/decodes compact active-order coordinate entries stored in Redis {@code rider:active_coords:{id}}.
 * Format: {@code status|pickupLat|pickupLng|dropoffLat|dropoffLng}
 */
public record ActiveOrderCoords(
        OrderStatus status,
        double pickupLat,
        double pickupLng,
        double dropoffLat,
        double dropoffLng
) {
    public String encode() {
        return status.name() + "|" + pickupLat + "|" + pickupLng + "|" + dropoffLat + "|" + dropoffLng;
    }

    public static String encode(OrderStatus status, double pickupLat, double pickupLng, double dropoffLat, double dropoffLng) {
        return status.name() + "|" + pickupLat + "|" + pickupLng + "|" + dropoffLat + "|" + dropoffLng;
    }

    public static Optional<ActiveOrderCoords> decode(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String[] parts = raw.split("\\|");
        if (parts.length != 5) {
            return Optional.empty();
        }
        try {
            return Optional.of(new ActiveOrderCoords(
                    OrderStatus.valueOf(parts[0]),
                    Double.parseDouble(parts[1]),
                    Double.parseDouble(parts[2]),
                    Double.parseDouble(parts[3]),
                    Double.parseDouble(parts[4])
            ));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    public RouteLeg toRouteLeg() {
        return new RouteLeg(pickupLat, pickupLng, dropoffLat, dropoffLng);
    }
}
