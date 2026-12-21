package com.tomato.service;

import com.tomato.config.TomatoConfig;
import com.tomato.dtos.RiderDtos.LiveRiderMeta;
import com.tomato.dtos.SupportDtos.LiveLocationToolResult;
import com.tomato.dtos.SupportDtos.OrderStatusToolResult;
import com.tomato.dtos.SupportDtos.OrderTimelineToolResult;
import com.tomato.entities.OrderStatus;
import com.tomato.entities.Role;
import com.tomato.filter.CurrentActor;
import com.tomato.repositories.DispatchOfferRepository;
import com.tomato.repositories.DispatchOfferRepository.OfferStats;
import com.tomato.repositories.OrderRepository;
import com.tomato.repositories.OrderRepository.OrderSupportProjection;
import com.tomato.service.DelayClassifierService.Classification;
import com.tomato.utils.EtaCalculator;
import com.tomato.utils.EtaCalculator.EtaEstimate;
import dev.langchain4j.agent.tool.Tool;
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Independent LangChain4j tools grounded strictly in live PostgreSQL and Redis state.
 * Request-scoped cache ensures all tool invocations share a single DB read per request.
 */
@RequestScoped
public class OrderSupportTools {

    @Inject
    OrderRepository orderRepository;

    @Inject
    DispatchOfferRepository offerRepository;

    @Inject
    RiderLocationService locationService;

    @Inject
    DelayClassifierService delayClassifier;

    @Inject
    CurrentActor currentActor;

    @Inject
    TomatoConfig config;

    private final List<String> toolsUsed = new ArrayList<>(3);
    private final Map<UUID, Optional<OrderSupportProjection>> projectionCache = new HashMap<>(2);
    private final Map<UUID, OfferStats> offerStatsCache = new HashMap<>(2);
    private final Map<UUID, Optional<LiveRiderMeta>> riderMetaCache = new HashMap<>(2);

    public void primeCache(UUID orderId, OrderSupportProjection projection, OfferStats stats, Optional<LiveRiderMeta> riderMeta) {
        projectionCache.put(orderId, Optional.of(projection));
        offerStatsCache.put(orderId, stats);
        if (projection.riderId() != null) {
            riderMetaCache.put(projection.riderId(), riderMeta);
        }
    }

    public List<String> getToolsUsed() {
        return List.copyOf(toolsUsed);
    }

    @Tool("Get real order status, payment state, restaurant, and lifecycle timestamps.")
    public OrderStatusToolResult getOrderStatus(String orderId) {
        toolsUsed.add("getOrderStatus");
        UUID id = parseUuid(orderId);
        if (id == null) {
            return new OrderStatusToolResult(false, "Invalid order_id UUID", null, null, null, null, false, null, null, null, null, null, null, null, null, null);
        }
        Optional<OrderSupportProjection> opt = loadProjection(id);
        if (opt.isEmpty()) {
            return new OrderStatusToolResult(false, "Order not found", id, null, null, null, false, null, null, null, null, null, null, null, null, null);
        }
        OrderSupportProjection o = opt.get();
        if (!canAccess(o)) {
            return new OrderStatusToolResult(false, "Access denied", id, null, null, null, false, null, null, null, null, null, null, null, null, null);
        }
        return new OrderStatusToolResult(
                true, null, o.orderId(), o.status(), o.paymentStatus(), o.restaurantName(),
                o.riderId() != null, o.riderId(),
                o.placedAt(), o.acceptedAt(), o.readyAt(), o.assignedAt(),
                o.pickedUpAt(), o.deliveredAt(), o.cancelledAt(), o.cancelReason()
        );
    }

    @Tool("Get live rider location, freshness, distance, and ETA for an order.")
    public LiveLocationToolResult getLiveLocationAndEta(String orderId) {
        toolsUsed.add("getLiveLocationAndEta");
        UUID id = parseUuid(orderId);
        if (id == null) {
            return new LiveLocationToolResult(false, "Invalid order_id UUID", null, false, false, null, null, null, null, null, null);
        }
        Optional<OrderSupportProjection> opt = loadProjection(id);
        if (opt.isEmpty()) {
            return new LiveLocationToolResult(false, "Order not found", id, false, false, null, null, null, null, null, null);
        }
        OrderSupportProjection o = opt.get();
        if (!canAccess(o)) {
            return new LiveLocationToolResult(false, "Access denied", id, false, false, null, null, null, null, null, null);
        }
        if (o.riderId() == null) {
            return new LiveLocationToolResult(true, null, id, false, false, null, null, null, null, null, null);
        }
        Instant now = Instant.now();
        Optional<LiveRiderMeta> metaOpt = loadRiderMeta(o.riderId());
        if (metaOpt.isEmpty()) {
            return new LiveLocationToolResult(true, null, id, true, false, null, null, null, null, null, null);
        }
        LiveRiderMeta m = metaOpt.get();
        long silentSec = Math.max(0L, (now.toEpochMilli() - m.lastSeenMs()) / 1000L);
        EtaEstimate eta = null;
        if (o.status() == OrderStatus.READY) {
            eta = EtaCalculator.estimatePickupAndDropoff(m.lat(), m.lng(), o.pickupLat(), o.pickupLng(),
                    o.dropoffLat(), o.dropoffLng(), config.dispatch().avgSpeedKmh(), config.dispatch().roadFactor(), now);
        } else if (o.status() == OrderStatus.PICKED_UP) {
            eta = EtaCalculator.estimateSingleLeg(m.lat(), m.lng(), o.dropoffLat(), o.dropoffLng(),
                    config.dispatch().avgSpeedKmh(), config.dispatch().roadFactor(), now);
        }
        return new LiveLocationToolResult(
                true, null, id, true, m.online(), m.lat(), m.lng(), silentSec,
                eta != null ? eta.distanceKm() : null,
                eta != null ? eta.etaSeconds() : null,
                eta != null ? eta.etaAt() : null
        );
    }

    @Tool("Get stage wait durations, dispatch offer retries, and classified delay reason.")
    public OrderTimelineToolResult getOrderTimelineAndDelay(String orderId) {
        toolsUsed.add("getOrderTimelineAndDelay");
        UUID id = parseUuid(orderId);
        if (id == null) {
            return new OrderTimelineToolResult(false, "Invalid order_id UUID", null, null, null, null, null, 0, 0, 0, null, null, 0.0);
        }
        Optional<OrderSupportProjection> opt = loadProjection(id);
        if (opt.isEmpty()) {
            return new OrderTimelineToolResult(false, "Order not found", id, null, null, null, null, 0, 0, 0, null, null, 0.0);
        }
        OrderSupportProjection o = opt.get();
        if (!canAccess(o)) {
            return new OrderTimelineToolResult(false, "Access denied", id, null, null, null, null, 0, 0, 0, null, null, 0.0);
        }
        Instant now = Instant.now();
        OfferStats stats = offerStatsCache.computeIfAbsent(id, orderRepositoryId -> offerRepository.findStatsByOrderId(orderRepositoryId));
        Optional<LiveRiderMeta> meta = o.riderId() != null ? loadRiderMeta(o.riderId()) : Optional.empty();
        Classification c = delayClassifier.classify(o, stats, meta, now);
        return new OrderTimelineToolResult(
                true, null, id,
                c.prepWaitSeconds(), c.dispatchWaitSeconds(), c.pickupWaitSeconds(), c.transitSeconds(),
                stats.totalOffers(), stats.expiredOffers(), stats.declinedOffers(),
                c.reason(), c.explanation(), c.minutesDelayed()
        );
    }

    private Optional<OrderSupportProjection> loadProjection(UUID id) {
        return projectionCache.computeIfAbsent(id, orderRepository::findSupportProjection);
    }

    private Optional<LiveRiderMeta> loadRiderMeta(UUID riderId) {
        return riderMetaCache.computeIfAbsent(riderId, locationService::getLiveMeta);
    }

    private boolean canAccess(OrderSupportProjection o) {
        Role role = currentActor.role();
        UUID actorId = currentActor.actorId();
        return switch (role) {
            case ADMIN -> true;
            case CUSTOMER -> o.customerId().equals(actorId);
            case RESTAURANT -> o.restaurantId().equals(actorId);
            case RIDER -> actorId.equals(o.riderId());
        };
    }

    private static UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
