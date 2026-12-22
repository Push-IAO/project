package com.tomato.service;

import com.tomato.config.TomatoConfig;
import com.tomato.dtos.RiderDtos.LiveRiderMeta;
import com.tomato.dtos.SupportDtos.LiveLocationToolResult;
import com.tomato.dtos.SupportDtos.OrderStatusToolResult;
import com.tomato.dtos.SupportDtos.OrderTimelineToolResult;
import com.tomato.filter.CurrentActor;
import com.tomato.repositories.DispatchOfferRepository;
import com.tomato.repositories.DispatchOfferRepository.OfferStats;
import com.tomato.repositories.OrderRepository;
import com.tomato.repositories.OrderRepository.OrderSupportProjection;
import com.tomato.service.DelayClassifierService.Classification;
import com.tomato.utils.EtaCalculator;
import com.tomato.utils.EtaCalculator.EtaEstimate;
import com.tomato.utils.OrderAccessPolicy;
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
            return OrderStatusToolResult.error(null, "Invalid order_id UUID");
        }
        Optional<OrderSupportProjection> opt = loadProjection(id);
        if (opt.isEmpty()) {
            return OrderStatusToolResult.error(id, "Order not found");
        }
        OrderSupportProjection o = opt.get();
        if (!canAccess(o)) {
            return OrderStatusToolResult.error(id, "Access denied");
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
            return LiveLocationToolResult.error(null, "Invalid order_id UUID");
        }
        Optional<OrderSupportProjection> opt = loadProjection(id);
        if (opt.isEmpty()) {
            return LiveLocationToolResult.error(id, "Order not found");
        }
        OrderSupportProjection o = opt.get();
        if (!canAccess(o)) {
            return LiveLocationToolResult.error(id, "Access denied");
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
        EtaEstimate eta = EtaCalculator.forOrder(o.status(), m.lat(), m.lng(), o.pickupLat(), o.pickupLng(),
                o.dropoffLat(), o.dropoffLng(), config.dispatch().avgSpeedKmh(), config.dispatch().roadFactor(), now);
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
            return OrderTimelineToolResult.error(null, "Invalid order_id UUID");
        }
        Optional<OrderSupportProjection> opt = loadProjection(id);
        if (opt.isEmpty()) {
            return OrderTimelineToolResult.error(id, "Order not found");
        }
        OrderSupportProjection o = opt.get();
        if (!canAccess(o)) {
            return OrderTimelineToolResult.error(id, "Access denied");
        }
        Instant now = Instant.now();
        OfferStats stats = offerStatsCache.computeIfAbsent(id, offerRepository::findStatsByOrderId);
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
        return OrderAccessPolicy.canView(currentActor.role(), currentActor.actorId(),
                o.customerId(), o.restaurantId(), o.riderId());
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
