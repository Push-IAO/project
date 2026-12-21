package com.tomato.service;

import com.tomato.advice.ApiException;
import com.tomato.config.RedisKeys;
import com.tomato.config.RedisScripts;
import com.tomato.config.TomatoConfig;
import com.tomato.dtos.OrderDtos.CreateOrderRequest;
import com.tomato.dtos.OrderDtos.LivePoint;
import com.tomato.dtos.OrderDtos.OrderItemRequest;
import com.tomato.dtos.OrderDtos.OrderItemResponse;
import com.tomato.dtos.OrderDtos.OrderResponse;
import com.tomato.dtos.OrderDtos.OrderTrackingEvent;
import com.tomato.dtos.OrderDtos.UpdateOrderStatusRequest;
import com.tomato.dtos.RiderDtos.LiveRiderMeta;
import com.tomato.entities.IdempotencyKeyEntity;
import com.tomato.entities.OrderEntity;
import com.tomato.entities.OrderItemEntity;
import com.tomato.entities.OrderStatus;
import com.tomato.entities.OrderStatusHistoryEntity;
import com.tomato.entities.PaymentStatus;
import com.tomato.entities.Role;
import com.tomato.repositories.DispatchOfferRepository;
import com.tomato.repositories.IdempotencyKeyRepository;
import com.tomato.repositories.OrderRepository;
import com.tomato.repositories.OrderStatusHistoryRepository;
import com.tomato.repositories.RestaurantRepository;
import com.tomato.repositories.RiderRepository;
import com.tomato.utils.EtaCalculator;
import com.tomato.utils.EtaCalculator.EtaEstimate;
import com.tomato.utils.JsonCodec;
import com.tomato.utils.OrderStateMachine;
import com.tomato.utils.PayloadHasher;
import com.tomato.utils.UuidV7;
import io.quarkus.redis.datasource.RedisDataSource;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Status;
import jakarta.transaction.Synchronization;
import jakarta.transaction.TransactionSynchronizationRegistry;
import jakarta.transaction.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@ApplicationScoped
public class OrderService {

    private static final int IDEMPOTENCY_TTL_SECONDS = 86_400;

    public record CreateOrderOutcome(OrderResponse order, boolean replayed) {
    }

    @Inject
    TomatoConfig config;

    @Inject
    OrderRepository orderRepository;

    @Inject
    RestaurantRepository restaurantRepository;

    @Inject
    RiderRepository riderRepository;

    @Inject
    DispatchOfferRepository offerRepository;

    @Inject
    OrderStatusHistoryRepository historyRepository;

    @Inject
    IdempotencyKeyRepository idempotencyKeyRepository;

    @Inject
    RiderLocationService locationService;

    @Inject
    DispatchQueueService dispatchQueueService;

    @Inject
    TrackingHubService trackingHub;

    @Inject
    RedisDataSource redis;

    @Inject
    RedisLuaExecutor lua;

    @Inject
    JsonCodec json;

    @Inject
    TransactionSynchronizationRegistry txSync;

    @Transactional
    public CreateOrderOutcome createOrder(UUID actorId, Role role, String idempotencyKey, CreateOrderRequest req) {
        if (role != Role.CUSTOMER && role != Role.ADMIN) {
            throw ApiException.forbidden("FORBIDDEN", "Only customers or admins can place orders");
        }
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw ApiException.badRequest("MISSING_IDEMPOTENCY_KEY", "Idempotency-Key header is required");
        }
        String key = idempotencyKey.trim();
        String requestHash = PayloadHasher.sha256Hex(json.toJson(req));

        // 1) Durable idempotency check (also catches concurrent retries via unique constraint).
        Optional<IdempotencyKeyEntity> existing = idempotencyKeyRepository.findByActorAndKey(actorId, key);
        if (existing.isPresent()) {
            return replayOrConflict(existing.get(), requestHash);
        }

        RestaurantRepository.RestaurantCoords restaurant = restaurantRepository.findCoordsById(req.restaurant_id())
                .orElseThrow(() -> ApiException.notFound("RESTAURANT_NOT_FOUND", "Restaurant not found"));

        Instant now = Instant.now();
        UUID orderId = UuidV7.next();

        OrderEntity order = new OrderEntity();
        order.id = orderId;
        order.customerId = actorId;
        order.restaurantId = restaurant.id();
        order.status = OrderStatus.PLACED;
        order.paymentStatus = PaymentStatus.PENDING;
        order.pickupLat = req.pickup_lat() != null ? req.pickup_lat() : restaurant.lat();
        order.pickupLng = req.pickup_lng() != null ? req.pickup_lng() : restaurant.lng();
        order.dropoffLat = req.dropoff_lat();
        order.dropoffLng = req.dropoff_lng();
        order.placedAt = now;
        order.updatedAt = now;

        BigDecimal total = BigDecimal.ZERO;
        for (OrderItemRequest itemReq : req.items()) {
            OrderItemEntity item = new OrderItemEntity();
            item.id = UuidV7.next();
            item.order = order;
            item.name = itemReq.name().trim();
            item.quantity = itemReq.quantity();
            item.unitPrice = itemReq.unit_price().setScale(2, RoundingMode.HALF_UP);
            item.lineTotal = item.unitPrice.multiply(BigDecimal.valueOf(item.quantity)).setScale(2, RoundingMode.HALF_UP);
            total = total.add(item.lineTotal);
            order.items.add(item);
        }
        order.total = total.setScale(2, RoundingMode.HALF_UP);

        orderRepository.persist(order);
        orderRepository.flush();

        // Insert idempotency row with ON CONFLICT DO NOTHING to survive simultaneous identical POSTs.
        boolean claimed = idempotencyKeyRepository.insertIfAbsent(UuidV7.next(), actorId, key, requestHash, orderId, now);
        if (!claimed) {
            IdempotencyKeyEntity winner = idempotencyKeyRepository.findByActorAndKey(actorId, key)
                    .orElseThrow(() -> ApiException.conflict("IDEMPOTENCY_CONFLICT", "Concurrent idempotent request conflict"));
            // Remove the losing duplicate order row inside this transaction.
            orderRepository.delete(order);
            return replayOrConflict(winner, requestHash);
        }

        recordHistory(orderId, null, OrderStatus.PLACED, actorId, role, "order_created", now);

        OrderResponse response = toResponse(order, Optional.empty(), null);
        cacheIdempotencyInRedis(actorId, key, orderId);
        return new CreateOrderOutcome(response, false);
    }

    public OrderResponse getOrder(UUID orderId, UUID actorId, Role role) {
        OrderEntity order = orderRepository.findDetailById(orderId)
                .orElseThrow(() -> ApiException.notFound("ORDER_NOT_FOUND", "Order not found"));
        assertCanViewOrder(order, actorId, role);

        Optional<LiveRiderMeta> riderMeta = order.riderId != null
                ? locationService.getLiveMeta(order.riderId)
                : Optional.empty();
        EtaEstimate eta = computeEta(order, riderMeta, Instant.now());
        return toResponse(order, riderMeta, eta);
    }

    public OrderTrackingEvent buildSnapshot(UUID orderId, UUID actorId, Role role) {
        OrderResponse order = getOrder(orderId, actorId, role);
        return new OrderTrackingEvent(
                "snapshot",
                order.id(),
                order.status(),
                order.payment_status(),
                order.rider_id(),
                order.rider_location() != null ? order.rider_location().lat() : null,
                order.rider_location() != null ? order.rider_location().lng() : null,
                order.rider_location() != null ? order.rider_location().online() : null,
                order.eta_seconds(),
                order.eta_at(),
                Instant.now()
        );
    }

    @Transactional
    public OrderResponse updateStatus(UUID orderId, UUID actorId, Role role, UpdateOrderStatusRequest req) {
        OrderEntity order = orderRepository.findDetailById(orderId)
                .orElseThrow(() -> ApiException.notFound("ORDER_NOT_FOUND", "Order not found"));

        OrderStatus from = order.status;
        OrderStatus to = req.status();

        if (!OrderStateMachine.canTransition(from, to)) {
            throw ApiException.conflict("ILLEGAL_TRANSITION",
                    "Cannot transition order from " + from + " to " + to);
        }
        if (!OrderStateMachine.isRoleAllowed(from, to, role)) {
            throw ApiException.forbidden("FORBIDDEN_TRANSITION",
                    "Role " + role + " is not allowed to transition order from " + from + " to " + to);
        }
        assertTransitionOwnership(order, to, actorId, role);

        if (OrderStateMachine.requiresPaymentSuccess(from, to) && order.paymentStatus != PaymentStatus.SUCCEEDED) {
            throw ApiException.conflict("PAYMENT_REQUIRED",
                    "Order cannot be accepted until payment succeeds");
        }

        Instant now = Instant.now();
        order.status = to;
        order.updatedAt = now;
        switch (to) {
            case ACCEPTED -> order.acceptedAt = now;
            case READY -> order.readyAt = now;
            case PICKED_UP -> order.pickedUpAt = now;
            case DELIVERED -> order.deliveredAt = now;
            case CANCELLED -> {
                order.cancelledAt = now;
                order.cancelReason = req.reason();
            }
            default -> {
            }
        }

        recordHistory(orderId, from, to, actorId, role, req.reason(), now);

        if (to == OrderStatus.CANCELLED) {
            offerRepository.cancelAllPendingOffersForOrder(orderId, now);
            if (order.riderId != null) {
                releaseRiderSlotAfterCommit(order.riderId, orderId);
            }
        } else if (to == OrderStatus.DELIVERED && order.riderId != null) {
            releaseRiderSlotAfterCommit(order.riderId, orderId);
        }

        // Enqueue READY orders to Redis Stream ONLY after transaction commits so worker reads committed state.
        if (to == OrderStatus.READY) {
            runAfterCommit(() -> dispatchQueueService.enqueueOrder(orderId, 1));
        }

        Optional<LiveRiderMeta> riderMeta = order.riderId != null
                ? locationService.getLiveMeta(order.riderId)
                : Optional.empty();
        EtaEstimate eta = computeEta(order, riderMeta, now);

        OrderTrackingEvent event = new OrderTrackingEvent(
                "status",
                order.id,
                order.status,
                order.paymentStatus,
                order.riderId,
                riderMeta.map(LiveRiderMeta::lat).orElse(null),
                riderMeta.map(LiveRiderMeta::lng).orElse(null),
                riderMeta.map(LiveRiderMeta::online).orElse(null),
                eta != null ? eta.etaSeconds() : null,
                eta != null ? eta.etaAt() : null,
                now
        );
        runAfterCommit(() -> trackingHub.publish(event));

        return toResponse(order, riderMeta, eta);
    }

    private CreateOrderOutcome replayOrConflict(IdempotencyKeyEntity existing, String requestHash) {
        if (!existing.requestHash.equals(requestHash)) {
            throw ApiException.conflict("IDEMPOTENCY_CONFLICT",
                    "Idempotency-Key was already used with a different request payload");
        }
        OrderEntity order = orderRepository.findDetailById(existing.orderId)
                .orElseThrow(() -> ApiException.notFound("ORDER_NOT_FOUND", "Original order not found"));
        return new CreateOrderOutcome(toResponse(order, Optional.empty(), null), true);
    }

    private void releaseRiderSlotAfterCommit(UUID riderId, UUID orderId) {
        riderRepository.atomicDecrementActiveOrders(riderId);
        runAfterCommit(() -> {
            try {
                lua.eval(
                        RedisScripts.RELEASE_RIDER_SLOT,
                        List.of(RedisKeys.riderMeta(riderId), RedisKeys.riderActiveOrders(riderId)),
                        List.of(orderId.toString())
                );
            } catch (RuntimeException ignored) {
            }
        });
    }

    private void runAfterCommit(Runnable action) {
        txSync.registerInterposedSynchronization(new Synchronization() {
            @Override
            public void beforeCompletion() {
            }

            @Override
            public void afterCompletion(int status) {
                if (status == Status.STATUS_COMMITTED) {
                    action.run();
                }
            }
        });
    }

    private void cacheIdempotencyInRedis(UUID actorId, String key, UUID orderId) {
        try {
            redis.value(String.class).setex(
                    RedisKeys.idempotencyOrder(actorId, key),
                    Duration.ofSeconds(IDEMPOTENCY_TTL_SECONDS).toSeconds(),
                    orderId.toString()
            );
        } catch (RuntimeException ignored) {
        }
    }

    private void recordHistory(UUID orderId, OrderStatus from, OrderStatus to, UUID actorId, Role role, String reason, Instant now) {
        OrderStatusHistoryEntity entry = new OrderStatusHistoryEntity();
        entry.id = UuidV7.next();
        entry.orderId = orderId;
        entry.fromStatus = from;
        entry.toStatus = to;
        entry.actorId = actorId;
        entry.actorRole = role;
        entry.reason = reason;
        entry.createdAt = now;
        historyRepository.persist(entry);
    }

    private void assertCanViewOrder(OrderEntity order, UUID actorId, Role role) {
        if (role == Role.ADMIN) {
            return;
        }
        boolean allowed = switch (role) {
            case CUSTOMER -> order.customerId.equals(actorId);
            case RESTAURANT -> order.restaurantId.equals(actorId);
            case RIDER -> actorId.equals(order.riderId);
            default -> false;
        };
        if (!allowed) {
            throw ApiException.forbidden("FORBIDDEN", "You do not have access to this order");
        }
    }

    private void assertTransitionOwnership(OrderEntity order, OrderStatus to, UUID actorId, Role role) {
        if (role == Role.ADMIN) {
            return;
        }
        boolean ok = switch (role) {
            case CUSTOMER -> order.customerId.equals(actorId) && to == OrderStatus.CANCELLED;
            case RESTAURANT -> order.restaurantId.equals(actorId);
            case RIDER -> actorId.equals(order.riderId);
            default -> false;
        };
        if (!ok) {
            throw ApiException.forbidden("FORBIDDEN", "Actor does not own this order for transition to " + to);
        }
    }

    private EtaEstimate computeEta(OrderEntity order, Optional<LiveRiderMeta> riderMeta, Instant now) {
        if (order.status.isTerminal() || riderMeta.isEmpty()) {
            return null;
        }
        LiveRiderMeta m = riderMeta.get();
        double speed = config.dispatch().avgSpeedKmh();
        double factor = config.dispatch().roadFactor();
        if (order.status == OrderStatus.READY) {
            return EtaCalculator.estimatePickupAndDropoff(
                    m.lat(), m.lng(),
                    order.pickupLat, order.pickupLng,
                    order.dropoffLat, order.dropoffLng,
                    speed, factor, now
            );
        }
        if (order.status == OrderStatus.PICKED_UP) {
            return EtaCalculator.estimateSingleLeg(
                    m.lat(), m.lng(),
                    order.dropoffLat, order.dropoffLng,
                    speed, factor, now
            );
        }
        return null;
    }

    private OrderResponse toResponse(OrderEntity order, Optional<LiveRiderMeta> riderMeta, EtaEstimate eta) {
        List<OrderItemResponse> itemDtos = order.items.stream()
                .map(i -> new OrderItemResponse(i.id, i.name, i.quantity, i.unitPrice, i.lineTotal))
                .toList();
        LivePoint livePoint = riderMeta
                .map(m -> new LivePoint(m.lat(), m.lng(), Instant.ofEpochMilli(m.lastSeenMs()), m.online()))
                .orElse(null);

        return new OrderResponse(
                order.id,
                order.status,
                order.total,
                order.paymentStatus,
                order.customerId,
                order.restaurantId,
                order.riderId,
                order.pickupLat,
                order.pickupLng,
                order.dropoffLat,
                order.dropoffLng,
                itemDtos,
                livePoint,
                eta != null ? eta.etaSeconds() : null,
                eta != null ? eta.etaAt() : null,
                order.cancelReason,
                order.placedAt,
                order.paidAt,
                order.acceptedAt,
                order.readyAt,
                order.assignedAt,
                order.pickedUpAt,
                order.deliveredAt,
                order.cancelledAt,
                order.updatedAt
        );
    }
}
