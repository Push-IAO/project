package com.tomato.entities;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "dispatch_offers")
public class DispatchOfferEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    public UUID id;

    @Column(name = "order_id", nullable = false, updatable = false)
    public UUID orderId;

    @Column(name = "rider_id", nullable = false, updatable = false)
    public UUID riderId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    public OfferStatus status;

    @Column(name = "distance_km", nullable = false)
    public double distanceKm;

    @Column(name = "batch_group_id")
    public UUID batchGroupId;

    @Column(name = "route_detour_km", nullable = false)
    public double routeDetourKm;

    @Column(name = "surge_multiplier", nullable = false, precision = 4, scale = 2)
    public java.math.BigDecimal surgeMultiplier = java.math.BigDecimal.ONE;

    @Column(name = "expires_at", nullable = false)
    public Instant expiresAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    public Instant createdAt;

    @Column(name = "responded_at")
    public Instant respondedAt;
}
