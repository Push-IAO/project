package com.tomato.service;

import com.tomato.advice.ApiException;
import com.tomato.config.RedisKeys;
import com.tomato.dtos.OrderDtos.OrderItemRequest;
import com.tomato.dtos.OrderDtos.CreateOrderRequest;
import com.tomato.dtos.OrderDtos.UpdateOrderStatusRequest;
import com.tomato.entities.OrderEntity;
import com.tomato.entities.OrderStatus;
import com.tomato.entities.PaymentStatus;
import com.tomato.entities.Role;
import com.tomato.repositories.OrderRepository;
import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.redis.datasource.keys.KeyCommands;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderServiceUnitTest {

    @Test
    void createOrderRejectsBlankIdempotencyKeyAndUnauthorizedRole() {
        OrderService svc = new OrderService();
        CreateOrderRequest req = new CreateOrderRequest(
                UUID.randomUUID(),
                12.97,
                77.59,
                null,
                null,
                List.of(new OrderItemRequest("Dosa", 1, new BigDecimal("10.00")))
        );

        ApiException roleEx = assertThrows(ApiException.class,
                () -> svc.createOrder(UUID.randomUUID(), Role.RIDER, "key-1", req));
        assertEquals(403, roleEx.getStatus());
        assertEquals("FORBIDDEN", roleEx.getCode());

        ApiException keyEx = assertThrows(ApiException.class,
                () -> svc.createOrder(UUID.randomUUID(), Role.CUSTOMER, "   ", req));
        assertEquals(400, keyEx.getStatus());
        assertEquals("MISSING_IDEMPOTENCY_KEY", keyEx.getCode());
    }

    @Test
    void updateStatusBlocksAcceptWhenPaymentNotSucceeded() {
        UUID orderId = UUID.randomUUID();
        UUID restId = UUID.randomUUID();
        OrderEntity order = new OrderEntity();
        order.id = orderId;
        order.restaurantId = restId;
        order.customerId = UUID.randomUUID();
        order.status = OrderStatus.PLACED;
        order.paymentStatus = PaymentStatus.PENDING;

        OrderService svc = new OrderService();
        svc.orderRepository = new OrderRepository() {
            @Override
            public Optional<OrderEntity> findDetailById(UUID id) {
                return Optional.of(order);
            }
        };

        ApiException ex = assertThrows(ApiException.class,
                () -> svc.updateStatus(orderId, restId, Role.RESTAURANT, new UpdateOrderStatusRequest(OrderStatus.ACCEPTED, null)));
        assertEquals(409, ex.getStatus());
        assertEquals("PAYMENT_REQUIRED", ex.getCode());
    }

    @Test
    void updateStatusEnforcesOwnershipAndNotFound() {
        UUID orderId = UUID.randomUUID();
        UUID restId = UUID.randomUUID();
        OrderEntity order = new OrderEntity();
        order.id = orderId;
        order.restaurantId = restId;
        order.customerId = UUID.randomUUID();
        order.status = OrderStatus.ACCEPTED;
        order.paymentStatus = PaymentStatus.SUCCEEDED;

        OrderService svc = new OrderService();
        svc.orderRepository = new OrderRepository() {
            @Override
            public Optional<OrderEntity> findDetailById(UUID id) {
                return Optional.empty();
            }
        };
        ApiException nf = assertThrows(ApiException.class,
                () -> svc.updateStatus(orderId, restId, Role.RESTAURANT, new UpdateOrderStatusRequest(OrderStatus.READY, null)));
        assertEquals(404, nf.getStatus());

        svc.orderRepository = new OrderRepository() {
            @Override
            public Optional<OrderEntity> findDetailById(UUID id) {
                return Optional.of(order);
            }
        };
        ApiException forb = assertThrows(ApiException.class,
                () -> svc.updateStatus(orderId, UUID.randomUUID(), Role.RESTAURANT, new UpdateOrderStatusRequest(OrderStatus.READY, null)));
        assertEquals(403, forb.getStatus());
    }

    @Test
    void updateStatusRejectsIllegalTransition() {
        UUID orderId = UUID.randomUUID();
        UUID restId = UUID.randomUUID();
        OrderEntity order = new OrderEntity();
        order.id = orderId;
        order.restaurantId = restId;
        order.customerId = UUID.randomUUID();
        order.status = OrderStatus.DELIVERED;
        order.paymentStatus = PaymentStatus.SUCCEEDED;

        OrderService svc = new OrderService();
        svc.orderRepository = new OrderRepository() {
            @Override
            public Optional<OrderEntity> findDetailById(UUID id) {
                return Optional.of(order);
            }
        };

        ApiException ex = assertThrows(ApiException.class,
                () -> svc.updateStatus(orderId, restId, Role.RESTAURANT, new UpdateOrderStatusRequest(OrderStatus.READY, null)));
        assertEquals(409, ex.getStatus());
        assertEquals("ILLEGAL_TRANSITION", ex.getCode());
    }

    @Test
    @SuppressWarnings("unchecked")
    void shrinkTerminalOrderRedisKeysDeletesTriedAndShrinksAssignedTtlTo300s() {
        UUID orderId = UUID.randomUUID();
        Set<String> deleted = new HashSet<>();
        Map<String, Integer> expired = new HashMap<>();

        KeyCommands<String> keys = (KeyCommands<String>) Proxy.newProxyInstance(
                KeyCommands.class.getClassLoader(),
                new Class<?>[]{KeyCommands.class},
                (p, m, args) -> switch (m.getName()) {
                    case "del" -> {
                        deleted.add(args[0] instanceof String[] a ? a[0] : (String) args[0]);
                        yield 1;
                    }
                    case "expire" -> {
                        expired.put((String) args[0], ((Number) args[1]).intValue());
                        yield true;
                    }
                    default -> null;
                }
        );
        OrderService svc = new OrderService();
        svc.redis = (RedisDataSource) Proxy.newProxyInstance(
                RedisDataSource.class.getClassLoader(),
                new Class<?>[]{RedisDataSource.class},
                (p, m, args) -> "key".equals(m.getName()) ? keys : null
        );

        svc.shrinkTerminalOrderRedisKeys(orderId);
        assertTrue(deleted.contains(RedisKeys.dispatchTried(orderId)));
        assertEquals(300, expired.get(RedisKeys.dispatchAssigned(orderId)));
    }

    @Test
    void getOrderEnforcesAccessControl() {
        UUID orderId = UUID.randomUUID();
        OrderEntity order = new OrderEntity();
        order.id = orderId;
        order.customerId = UUID.randomUUID();
        order.restaurantId = UUID.randomUUID();
        order.riderId = UUID.randomUUID();
        order.status = OrderStatus.READY;
        order.paymentStatus = PaymentStatus.SUCCEEDED;
        order.total = BigDecimal.TEN;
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
        svc.locationService = new RiderLocationService() {
            @Override
            public Optional<com.tomato.dtos.RiderDtos.LiveRiderMeta> getLiveMeta(UUID riderId) {
                return Optional.empty();
            }
        };

        ApiException ex = assertThrows(ApiException.class,
                () -> svc.getOrder(orderId, UUID.randomUUID(), Role.CUSTOMER));
        assertEquals(403, ex.getStatus());

        assertEquals(orderId, svc.getOrder(orderId, order.customerId, Role.CUSTOMER).id());
        assertEquals(orderId, svc.getOrder(orderId, UUID.randomUUID(), Role.ADMIN).id());
    }
}
