package com.tomato.dtos;

import com.tomato.entities.OfferStatus;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class RiderDtos {

    private RiderDtos() {
    }

    public record RiderLocationRequest(
            @NotNull @DecimalMin("-90.0") @DecimalMax("90.0") Double lat,
            @NotNull @DecimalMin("-180.0") @DecimalMax("180.0") Double lng,
            Double heading,
            @DecimalMin("0.0") Double speed_kmh,
            Instant recorded_at
    ) {
    }

    public record RiderLocationResponse(
            UUID rider_id,
            String status,
            double lat,
            double lng,
            Instant last_seen_at,
            int active_orders
    ) {
    }

    public record RiderOfferItem(
            UUID offer_id,
            UUID order_id,
            OfferStatus status,
            double distance_km,
            Instant expires_at,
            UUID batch_group_id,
            double route_detour_km,
            BigDecimal surge_multiplier,
            boolean is_batched
    ) {
        public RiderOfferItem(UUID offer_id, UUID order_id, OfferStatus status, double distance_km, Instant expires_at) {
            this(offer_id, order_id, status, distance_km, expires_at, null, 0.0, BigDecimal.ONE, false);
        }
    }

    public record RiderOffersResponse(List<RiderOfferItem> offers) {
    }

    public record AcceptOfferResponse(
            UUID offer_id,
            UUID order_id,
            UUID rider_id,
            String status,
            int active_orders,
            Long eta_seconds,
            Instant eta_at,
            UUID batch_group_id,
            double route_detour_km,
            BigDecimal surge_multiplier
    ) {
    }

    public record DeclineOfferResponse(
            UUID offer_id,
            UUID order_id,
            OfferStatus status
    ) {
    }

    public record LiveRiderMeta(
            UUID riderId,
            double lat,
            double lng,
            long lastSeenMs,
            boolean online,
            int capacity,
            int activeOrders
    ) {
    }
}
