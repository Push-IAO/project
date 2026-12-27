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
import com.tomato.utils.OrderAccessPolicy;
import com.tomato.utils.OrderStateMachine;
import com.tomato.utils.PayloadHasher;
import com.tomato.utils.UuidV7;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.redis.datasource.value.SetArgs;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Status;
import jakarta.transaction.Synchronization;
import jakarta.transaction.TransactionSynchronizationRegistry;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@ApplicationScoped
public class OrderService {

    private static final Logger LOG = Logger.getLogger(OrderService.class);
    private static final int TERMINAL_ASSIGNED_TTL_SECONDS = 300;
    private static final int IDEMPOTENCY_LOCK_SECONDS = 30;
    private static final long IDEMPOTENCY_WAIT_BUDGET_MS = 2_000L;
    private static final int MAX_RESTAURANT_CACHE = 1_000;
    private static final String LOCK_SENTINEL = "IN_PROGRESS";

    public record CreateOrderOutcome(OrderResponse order, boolean replayed) {
    }

    // Small bounded cache for immutable restaurant pickup coordinates.
    private final ConcurrentHashMap<UUID, RestaurantRepository.RestaurantCoords> restaurantCoordsCache = new ConcurrentHashMap<>();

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
    SurgeService surgeService;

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

    // Non-transactional wrapper so concurrent duplicate requests wait without holding a JDBC connection.
    public CreateOrderOutcome createOrder(UUID actorId, Role role, String idempotencyKey, CreateOrderRequest req) {
        if (role != Role.CUSTOMER && role != Role.ADMIN) {
            throw ApiException.forbidden("FORBIDDEN", "Only customers or admins can place orders");
        }
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw ApiException.badRequest("MISSING_IDEMPOTENCY_KEY", "Idempotency-Key header is required");
        }
        String key = idempotencyKey.trim();
        String requestHash = PayloadHasher.sha256Hex(json.toJson(req));
        String redisKey = RedisKeys.idempotencyOrder(actorId, key);

        boolean lockAcquired = acquireIdempotencyLockOrWait(actorId, key, requestHash, redisKey);
        if (lockAcquired == false) {
            // Check whether Redis now has the completed orderId or Postgres committed it.
            Optional<CreateOrderOutcome> replayed = QuarkusTransaction.requiringNew().call(() ->
                    idempotencyKeyRepository.findByActorAndKey(actorId, key)
                            .map(rec -> replayOrConflict(rec, requestHash))
            );
            if (replayed.isPresent()) {
                return replayed.get();
            }
        }

        boolean shouldClearOnFailure = lockAcquired;
        try {
            return QuarkusTransaction.requiringNew().call(() ->
                    createOrderInTx(actorId, role, key, requestHash, redisKey, req, shouldClearOnFailure)
            );
        } catch (RuntimeException e) {
            if (shouldClearOnFailure) {
                clearRedisKeyQuietly(redisKey);
            }
            throw e;
        }
    }

    private boolean acquireIdempotencyLockOrWait(UUID actorId, String key, String requestHash, String redisKey) {
        long deadlineMs = System.currentTimeMillis() + IDEMPOTENCY_WAIT_BUDGET_MS;
        long backoffMs = 25L;
        while (true) {
            try {
                String cached = redis.value(String.class).get(redisKey);
                if (cached != null && !LOCK_SENTINEL.equals(cached)) {
                    return false;
                }
                if (!LOCK_SENTINEL.equals(cached)) {
                    boolean won = redis.value(String.class)
                            .setGet(redisKey, LOCK_SENTINEL, new SetArgs().nx().ex(IDEMPOTENCY_LOCK_SECONDS)) == null;
                    if (won) {
                        return true;
                    }
                }
            } catch (RuntimeException e) {
                LOG.warnf("Redis idempotency lock unavailable, falling back to Postgres: %s", e.getMessage());
                return false;
            }

            // Another request holds IN_PROGRESS: wait briefly without holding a DB connection.
            if (System.currentTimeMillis() >= deadlineMs) {
                throw ApiException.conflict("IDEMPOTENCY_IN_PROGRESS",
                        "A request with this Idempotency-Key is currently being processed");
            }
            try {
                Thread.sleep(backoffMs);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw ApiException.conflict("IDEMPOTENCY_IN_PROGRESS",
                        "Interrupted while waiting for concurrent idempotent request");
            }
            backoffMs = Math.min(150L, backoffMs * 2);
        }
    }

    CreateOrderOutcome createOrderInTx(
            UUID actorId, Role role, String key, String requestHash, String redisKey,
            CreateOrderRequest req, boolean lockAcquired
    ) {
        if (lockAcquired) {
            registerRollbackCleanup(redisKey);
        }

        // Durable Postgres idempotency check.
        Optional<IdempotencyKeyEntity> existing = idempotencyKeyRepository.findByActorAndKey(actorId, key);
        if (existing.isPresent()) {
            UUID existingOrderId = existing.get().orderId;
            runAfterCommit(() -> cacheIdempotencyInRedis(redisKey, existingOrderId));
            return replayOrConflict(existing.get(), requestHash);
        }

        RestaurantRepository.RestaurantCoords restaurant = resolveRestaurantCoords(req.restaurant_id());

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

        boolean claimed = idempotencyKeyRepository.insertIfAbsent(UuidV7.next(), actorId, key, requestHash, orderId, now);
        if (!claimed) {
            IdempotencyKeyEntity winner = idempotencyKeyRepository.findByActorAndKey(actorId, key)
                    .orElseThrow(() -> ApiException.conflict("IDEMPOTENCY_CONFLICT", "Concurrent idempotent request conflict"));
            orderRepository.delete(order);
            runAfterCommit(() -> cacheIdempotencyInRedis(redisKey, winner.orderId));
            return replayOrConflict(winner, requestHash);
        }

        recordHistory(orderId, null, OrderStatus.PLACED, actorId, role, "order_created", now);
        runAfterCommit(() -> cacheIdempotencyInRedis(redisKey, orderId));

        return new CreateOrderOutcome(toResponse(order, Optional.empty(), null), false);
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

        // Option A: payment.succeeded auto-accepts PLACED -> ACCEPTED; keep manual ACCEPTED idempotent for restaurants/admins.
        if (from == OrderStatus.ACCEPTED && to == OrderStatus.ACCEPTED
                && order.paymentStatus == PaymentStatus.SUCCEEDED
                && (role == Role.RESTAURANT || role == Role.ADMIN)) {
            assertTransitionOwnership(order, OrderStatus.ACCEPTED, actorId, role);
            Optional<LiveRiderMeta> riderMeta = order.riderId != null
                    ? locationService.getLiveMeta(order.riderId)
                    : Optional.empty();
            return toResponse(order, riderMeta, computeEta(order, riderMeta, Instant.now()));
        }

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

        if (to == OrderStatus.PICKED_UP && order.riderId != null) {
            UUID riderId = order.riderId;
            double pLat = order.pickupLat, pLng = order.pickupLng, dLat = order.dropoffLat, dLng = order.dropoffLng;
            runAfterCommit(() -> {
                try {
                    locationService.cacheActiveOrderCoords(riderId, orderId, OrderStatus.PICKED_UP, pLat, pLng, dLat, dLng);
                } catch (RuntimeException e) {
                    LOG.warnf("Failed updating active coords cache for order %s: %s", orderId, e.getMessage());
                }
            });
        } else if (to == OrderStatus.CANCELLED) {
            List<DispatchOfferRepository.OfferRiderRef> affectedOffers =
                    offerRepository.cancelAllPendingOffersReturningRefs(orderId, now);
            double pLat = order.pickupLat, pLng = order.pickupLng;
            runAfterCommit(() -> {
                surgeService.clearReadyDemand(orderId, pLat, pLng);
                shrinkTerminalOrderRedisKeys(orderId);
                for (DispatchOfferRepository.OfferRiderRef ref : affectedOffers) {
                    try {
                        redis.set(String.class).srem(RedisKeys.riderPendingOffers(ref.riderId()), ref.offerId().toString());
                    } catch (RuntimeException e) {
                        LOG.warnf("Failed removing cancelled offer %s from rider %s cache: %s", ref.offerId(), ref.riderId(), e.getMessage());
                    }
                }
            });
            if (order.riderId != null) {
                releaseRiderSlotAfterCommit(order.riderId, orderId);
            }
        } else if (to == OrderStatus.DELIVERED) {
            runAfterCommit(() -> shrinkTerminalOrderRedisKeys(orderId));
            if (order.riderId != null) {
                releaseRiderSlotAfterCommit(order.riderId, orderId);
            }
        }

        // Enqueue READY orders to Redis Stream and record zone demand ONLY after commit.
        if (to == OrderStatus.READY) {
            double pLat = order.pickupLat, pLng = order.pickupLng;
            runAfterCommit(() -> {
                surgeService.recordReadyDemand(orderId, pLat, pLng);
                dispatchQueueService.enqueueOrder(orderId, 1);
            });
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

    private RestaurantRepository.RestaurantCoords resolveRestaurantCoords(UUID restaurantId) {
        RestaurantRepository.RestaurantCoords cached = restaurantCoordsCache.get(restaurantId);
        if (cached != null) {
            return cached;
        }
        RestaurantRepository.RestaurantCoords found = restaurantRepository.findCoordsById(restaurantId)
                .orElseThrow(() -> ApiException.notFound("RESTAURANT_NOT_FOUND", "Restaurant not found"));
        if (restaurantCoordsCache.size() < MAX_RESTAURANT_CACHE) {
            restaurantCoordsCache.put(restaurantId, found);
        }
        return found;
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
                        List.of(
                                RedisKeys.riderMeta(riderId),
                                RedisKeys.riderActiveOrders(riderId),
                                RedisKeys.riderActiveCoords(riderId)
                        ),
                        List.of(orderId.toString())
                );
            } catch (RuntimeException e) {
                LOG.warnf("Failed releasing rider %s slot in Redis for order %s: %s", riderId, orderId, e.getMessage());
            }
        });
    }

    private void registerRollbackCleanup(String redisKey) {
        txSync.registerInterposedSynchronization(new Synchronization() {
            @Override
            public void beforeCompletion() {
            }

            @Override
            public void afterCompletion(int status) {
                if (status != Status.STATUS_COMMITTED) {
                    clearRedisKeyQuietly(redisKey);
                }
            }
        });
    }

    private void clearRedisKeyQuietly(String redisKey) {
        try {
            redis.key(String.class).del(redisKey);
        } catch (RuntimeException e) {
            LOG.warnf("Failed clearing Redis idempotency lock %s: %s", redisKey, e.getMessage());
        }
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

    private void shrinkTerminalOrderRedisKeys(UUID orderId) {
        try {
            redis.key(String.class).del(RedisKeys.dispatchTried(orderId));
            redis.key(String.class).expire(RedisKeys.dispatchAssigned(orderId), TERMINAL_ASSIGNED_TTL_SECONDS);
        } catch (RuntimeException e) {
            LOG.warnf("Failed shrinking terminal Redis keys for order %s: %s", orderId, e.getMessage());
        }
    }

    private void cacheIdempotencyInRedis(String redisKey, UUID orderId) {
        try {
            redis.value(String.class).setex(redisKey, config.dispatch().idempotencyTtlSeconds(), orderId.toString());
        } catch (RuntimeException e) {
            LOG.warnf("Failed caching idempotency key %s in Redis: %s", redisKey, e.getMessage());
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
        if (!OrderAccessPolicy.canView(role, actorId, order.customerId, order.restaurantId, order.riderId)) {
            throw ApiException.forbidden("FORBIDDEN", "You do not have access to this order");
        }
    }

    private void assertTransitionOwnership(OrderEntity order, OrderStatus to, UUID actorId, Role role) {
        if (!OrderAccessPolicy.canTransition(role, actorId, order.customerId, order.restaurantId, order.riderId, to)) {
            throw ApiException.forbidden("FORBIDDEN", "Actor does not own this order for transition to " + to);
        }
    }

    private EtaEstimate computeEta(OrderEntity order, Optional<LiveRiderMeta> riderMeta, Instant now) {
        if (order.status.isTerminal() || riderMeta.isEmpty()) {
            return null;
        }
        LiveRiderMeta m = riderMeta.get();
        return EtaCalculator.forOrder(
                order.status, m.lat(), m.lng(),
                order.pickupLat, order.pickupLng,
                order.dropoffLat, order.dropoffLng,
                config.dispatch().avgSpeedKmh(), config.dispatch().roadFactor(), now
        );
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
                order.batchGroupId,
                order.surgeMultiplier != null ? order.surgeMultiplier : BigDecimal.ONE,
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
