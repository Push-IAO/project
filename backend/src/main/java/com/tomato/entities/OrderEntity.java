package com.tomato.entities;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "orders")
public class OrderEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    public UUID id;

    @Column(name = "customer_id", nullable = false, updatable = false)
    public UUID customerId;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    public UUID restaurantId;

    @Column(name = "rider_id")
    public UUID riderId;

    @Column(name = "batch_group_id")
    public UUID batchGroupId;

    @Column(name = "surge_multiplier", nullable = false, precision = 4, scale = 2)
    public BigDecimal surgeMultiplier = BigDecimal.ONE;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    public OrderStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "payment_status", nullable = false, length = 32)
    public PaymentStatus paymentStatus;

    @Column(name = "total", nullable = false, precision = 12, scale = 2)
    public BigDecimal total;

    @Column(name = "pickup_lat", nullable = false)
    public double pickupLat;

    @Column(name = "pickup_lng", nullable = false)
    public double pickupLng;

    @Column(name = "dropoff_lat", nullable = false)
    public double dropoffLat;

    @Column(name = "dropoff_lng", nullable = false)
    public double dropoffLng;

    @Column(name = "cancel_reason")
    public String cancelReason;

    @Column(name = "placed_at", nullable = false, updatable = false)
    public Instant placedAt;

    @Column(name = "paid_at")
    public Instant paidAt;

    @Column(name = "accepted_at")
    public Instant acceptedAt;

    @Column(name = "ready_at")
    public Instant readyAt;

    @Column(name = "assigned_at")
    public Instant assignedAt;

    @Column(name = "picked_up_at")
    public Instant pickedUpAt;

    @Column(name = "delivered_at")
    public Instant deliveredAt;

    @Column(name = "cancelled_at")
    public Instant cancelledAt;

    @Column(name = "updated_at", nullable = false)
    public Instant updatedAt;

    @Version
    @Column(name = "version", nullable = false)
    public long version;

    @OneToMany(mappedBy = "order", cascade = CascadeType.PERSIST, fetch = FetchType.LAZY)
    public List<OrderItemEntity> items = new ArrayList<>();
}
