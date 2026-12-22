package com.tomato.service;

import com.tomato.advice.ApiException;
import com.tomato.dtos.OrderDtos.UpdateOrderStatusRequest;
import com.tomato.dtos.PaymentDtos.PaymentWebhookData;
import com.tomato.dtos.PaymentDtos.PaymentWebhookEvent;
import com.tomato.dtos.RiderDtos.LiveRiderMeta;
import com.tomato.entities.OrderEntity;
import com.tomato.entities.OrderStatus;
import com.tomato.entities.OrderStatusHistoryEntity;
import com.tomato.entities.PaymentStatus;
import com.tomato.entities.Role;
import com.tomato.repositories.OrderRepository;
import com.tomato.repositories.OrderRepository.OrderPaymentView;
import com.tomato.repositories.OrderStatusHistoryRepository;
import com.tomato.repositories.PaymentEventRepository;
import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.redis.datasource.stream.StreamCommands;
import io.quarkus.redis.datasource.stream.XAddArgs;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PreDeployBehaviorsUnitTest {

    @Test
    void paymentWebhookAutoAcceptsPlacedOrderAndRecordsHistory() {
        UUID orderId = UUID.randomUUID();
        List<OrderStatusHistoryEntity> persisted = new ArrayList<>();
        AtomicInteger markCalls = new AtomicInteger();

        PaymentWebhookService svc = new PaymentWebhookService();
        svc.orderRepository = new OrderRepository() {
            @Override
            public Optional<OrderPaymentView> findPaymentView(UUID id) {
                return Optional.of(new OrderPaymentView(orderId, OrderStatus.PLACED, null, new BigDecimal("25.00"), PaymentStatus.PENDING));
            }
            @Override
            public boolean atomicMarkPaymentSucceeded(UUID id, Instant now) {
                markCalls.incrementAndGet();
                return true;
            }
        };
        svc.paymentEventRepository = new PaymentEventRepository() {
            @Override
            public boolean insertIfAbsent(UUID id, String eventId, String eventType, UUID oid, BigDecimal amount, long ts, String json, String status, Instant now) {
                return true;
            }
        };
        svc.historyRepository = new OrderStatusHistoryRepository() {
            @Override
            public void persist(OrderStatusHistoryEntity entity) {
                persisted.add(entity);
            }
        };

        PaymentWebhookEvent evt = new PaymentWebhookEvent(
                "evt_1", "payment.succeeded", new PaymentWebhookData(orderId, new BigDecimal("25.00"))
        );
        var outcome = svc.processInSingleTx(evt, 1_700_000_000L, "{}", Instant.now());

        assertEquals("PROCESSED", outcome.ack().status());
        assertEquals(OrderStatus.ACCEPTED, outcome.trackingEvent().status());
        assertEquals(PaymentStatus.SUCCEEDED, outcome.trackingEvent().payment_status());
        assertEquals(1, markCalls.get());
        assertEquals(1, persisted.size());
        assertEquals(OrderStatus.PLACED, persisted.get(0).fromStatus);
        assertEquals(OrderStatus.ACCEPTED, persisted.get(0).toStatus);
        assertEquals("payment_succeeded", persisted.get(0).reason);
    }

    @Test
    void paymentWebhookDoesNotEmitAcceptHistoryForCancelledOrAlreadyPaidOrder() {
        UUID orderId = UUID.randomUUID();
        List<OrderStatusHistoryEntity> persisted = new ArrayList<>();
        AtomicInteger markCalls = new AtomicInteger();
        AtomicReference<OrderPaymentView> currentView = new AtomicReference<>(
                new OrderPaymentView(orderId, OrderStatus.CANCELLED, null, new BigDecimal("20.00"), PaymentStatus.PENDING)
        );

        PaymentWebhookService svc = new PaymentWebhookService();
        svc.orderRepository = new OrderRepository() {
            @Override
            public Optional<OrderPaymentView> findPaymentView(UUID id) {
                return Optional.of(currentView.get());
            }
            @Override
            public boolean atomicMarkPaymentSucceeded(UUID id, Instant now) {
                markCalls.incrementAndGet();
                return true;
            }
        };
        svc.paymentEventRepository = new PaymentEventRepository() {
            @Override
            public boolean insertIfAbsent(UUID id, String eventId, String eventType, UUID oid, BigDecimal amount, long ts, String json, String status, Instant now) {
                return true;
            }
        };
        svc.historyRepository = new OrderStatusHistoryRepository() {
            @Override
            public void persist(OrderStatusHistoryEntity entity) {
                persisted.add(entity);
            }
        };

        // Cancelled order: marked paid, no PLACED -> ACCEPTED history written.
        PaymentWebhookEvent evt1 = new PaymentWebhookEvent(
                "evt_cancel", "payment.succeeded", new PaymentWebhookData(orderId, new BigDecimal("20.00"))
        );
        svc.processInSingleTx(evt1, 1_700_000_000L, "{}", Instant.now());
        assertEquals(1, markCalls.get());
        assertTrue(persisted.isEmpty());

        // Already succeeded: neither updated nor logged again.
        currentView.set(new OrderPaymentView(orderId, OrderStatus.ACCEPTED, null, new BigDecimal("20.00"), PaymentStatus.SUCCEEDED));
        PaymentWebhookEvent evt2 = new PaymentWebhookEvent(
                "evt_paid", "payment.succeeded", new PaymentWebhookData(orderId, new BigDecimal("20.00"))
        );
        svc.processInSingleTx(evt2, 1_700_000_000L, "{}", Instant.now());
        assertEquals(1, markCalls.get());
        assertTrue(persisted.isEmpty());
    }

    @Test
    void dispatchQueueUsesNearlyExactMaxlenOnEnqueueAndDlq() {
        List<List<Object>> capturedArgs = new ArrayList<>();
        List<String> capturedKeys = new ArrayList<>();

        @SuppressWarnings("unchecked")
        StreamCommands<String, String, String> streamCmd = (StreamCommands<String, String, String>) Proxy.newProxyInstance(
                StreamCommands.class.getClassLoader(),
                new Class<?>[]{StreamCommands.class},
                (proxy, method, args) -> {
                    if ("xadd".equals(method.getName()) && args != null && args.length == 3 && args[1] instanceof XAddArgs xArgs) {
                        capturedKeys.add((String) args[0]);
                        capturedArgs.add(xArgs.toArgs());
                        return "1-0";
                    }
                    throw new UnsupportedOperationException(method.getName());
                }
        );

        RedisDataSource redis = (RedisDataSource) Proxy.newProxyInstance(
                RedisDataSource.class.getClassLoader(),
                new Class<?>[]{RedisDataSource.class},
                (proxy, method, args) -> {
                    if ("stream".equals(method.getName())) {
                        return streamCmd;
                    }
                    throw new UnsupportedOperationException(method.getName());
                }
        );

        DispatchQueueService queue = new DispatchQueueService();
        queue.config = DelayClassifierServiceTest.stubConfig();
        queue.redis = redis;

        UUID orderId = UUID.randomUUID();
        queue.enqueueOrder(orderId, 1);
        queue.sendToDlq(orderId, 10, "no_eligible_rider");

        assertEquals(List.of("dispatch:orders", "dispatch:dlq"), capturedKeys);
        assertEquals(List.of("MAXLEN", "~", "10000", "*"), capturedArgs.get(0));
        assertEquals(List.of("MAXLEN", "~", "2000", "*"), capturedArgs.get(1));
    }

    @Test
    void orderServiceKeepsAcceptedToAcceptedIdempotentWhenPaid() {
        UUID orderId = UUID.randomUUID();
        UUID restId = UUID.randomUUID();
        UUID custId = UUID.randomUUID();
        AtomicInteger historyCalls = new AtomicInteger();

        OrderEntity order = new OrderEntity();
        order.id = orderId;
        order.restaurantId = restId;
        order.customerId = custId;
        order.status = OrderStatus.ACCEPTED;
        order.paymentStatus = PaymentStatus.SUCCEEDED;
        order.total = new BigDecimal("19.99");
        order.placedAt = Instant.now();
        order.updatedAt = Instant.now();

        OrderService svc = new OrderService();
        svc.config = DelayClassifierServiceTest.stubConfig();
        svc.orderRepository = new OrderRepository() {
            @Override
            public Optional<OrderEntity> findDetailById(UUID id) {
                return Optional.of(order);
            }
        };
        svc.historyRepository = new OrderStatusHistoryRepository() {
            @Override
            public void persist(OrderStatusHistoryEntity entity) {
                historyCalls.incrementAndGet();
            }
        };
        svc.locationService = new RiderLocationService() {
            @Override
            public Optional<LiveRiderMeta> getLiveMeta(UUID riderId) {
                return Optional.empty();
            }
        };

        var resp = svc.updateStatus(orderId, restId, Role.RESTAURANT, new UpdateOrderStatusRequest(OrderStatus.ACCEPTED, null));
        assertEquals(OrderStatus.ACCEPTED, resp.status());
        assertEquals(0, historyCalls.get(), "Idempotent ACCEPTED must not append duplicate history");

        order.status = OrderStatus.PLACED;
        ApiException ex = assertThrows(ApiException.class,
                () -> svc.updateStatus(orderId, restId, Role.RESTAURANT, new UpdateOrderStatusRequest(OrderStatus.PLACED, null)));
        assertEquals("ILLEGAL_TRANSITION", ex.getCode());
    }
}
