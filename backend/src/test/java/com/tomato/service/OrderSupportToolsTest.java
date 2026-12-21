package com.tomato.service;

import com.tomato.dtos.RiderDtos.LiveRiderMeta;
import com.tomato.entities.DelayReason;
import com.tomato.entities.OrderStatus;
import com.tomato.entities.PaymentStatus;
import com.tomato.entities.Role;
import com.tomato.filter.CurrentActor;
import com.tomato.repositories.DispatchOfferRepository;
import com.tomato.repositories.DispatchOfferRepository.OfferStats;
import com.tomato.repositories.OrderRepository;
import com.tomato.repositories.OrderRepository.OrderSupportProjection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderSupportToolsTest {

    private OrderSupportTools tools;
    private AtomicInteger repoCalls;
    private AtomicInteger offerStatsCalls;
    private AtomicInteger liveMetaCalls;

    private UUID orderId;
    private UUID customerId;
    private UUID restaurantId;
    private UUID riderId;
    private Role activeRole;
    private UUID activeActorId;
    private Optional<OrderSupportProjection> storedOrder;
    private Optional<LiveRiderMeta> storedMeta;

    @BeforeEach
    void setup() {
        orderId = UUID.randomUUID();
        customerId = UUID.randomUUID();
        restaurantId = UUID.randomUUID();
        riderId = UUID.randomUUID();
        activeRole = Role.CUSTOMER;
        activeActorId = customerId;
        repoCalls = new AtomicInteger();
        offerStatsCalls = new AtomicInteger();
        liveMetaCalls = new AtomicInteger();
        storedOrder = Optional.empty();
        storedMeta = Optional.empty();

        tools = new OrderSupportTools();
        tools.config = DelayClassifierServiceTest.stubConfig();
        DelayClassifierService dc = new DelayClassifierService();
        dc.config = tools.config;
        tools.delayClassifier = dc;

        tools.orderRepository = new OrderRepository() {
            @Override
            public Optional<OrderSupportProjection> findSupportProjection(UUID id) {
                repoCalls.incrementAndGet();
                return storedOrder;
            }
        };
        tools.offerRepository = new DispatchOfferRepository() {
            @Override
            public OfferStats findStatsByOrderId(UUID id) {
                offerStatsCalls.incrementAndGet();
                return new OfferStats(2, 1, 0, 0);
            }
        };
        tools.locationService = new RiderLocationService() {
            @Override
            public Optional<LiveRiderMeta> getLiveMeta(UUID id) {
                liveMetaCalls.incrementAndGet();
                return storedMeta;
            }
        };
        tools.currentActor = new CurrentActor() {
            @Override public Role role() { return activeRole; }
            @Override public UUID actorId() { return activeActorId; }
        };
    }

    @Test
    void handlesInvalidUuidMissingOrderAndRbacAcrossAllTools() {
        assertFalse(tools.getOrderStatus("bad-uuid").found());
        assertFalse(tools.getLiveLocationAndEta("").found());
        assertFalse(tools.getOrderTimelineAndDelay(null).found());

        assertEquals("Order not found", tools.getOrderStatus(orderId.toString()).error());
        assertEquals("Order not found", tools.getLiveLocationAndEta(orderId.toString()).error());
        assertEquals("Order not found", tools.getOrderTimelineAndDelay(orderId.toString()).error());

        OrderSupportProjection o = projection(OrderStatus.READY, null);
        tools.primeCache(orderId, o, new OfferStats(0, 0, 0, 0), Optional.empty());
        activeRole = Role.CUSTOMER;
        activeActorId = UUID.randomUUID();
        assertEquals("Access denied", tools.getOrderStatus(orderId.toString()).error());
        assertEquals("Access denied", tools.getLiveLocationAndEta(orderId.toString()).error());
        assertEquals("Access denied", tools.getOrderTimelineAndDelay(orderId.toString()).error());
        assertEquals(9, tools.getToolsUsed().size());
    }

    @Test
    void primedCachePreventsDuplicateQueriesAndComputesEta() {
        Instant now = Instant.now();
        OrderSupportProjection ready = projection(OrderStatus.READY, riderId);
        LiveRiderMeta online = new LiveRiderMeta(riderId, 12.9600, 77.5800, now.minusSeconds(5).toEpochMilli(), true, 2, 1);
        tools.primeCache(orderId, ready, new OfferStats(1, 0, 0, 0), Optional.of(online));

        var status = tools.getOrderStatus(orderId.toString());
        assertTrue(status.found());
        assertEquals(OrderStatus.READY, status.status());

        var live = tools.getLiveLocationAndEta(orderId.toString());
        assertTrue(live.rider_assigned());
        assertTrue(live.rider_online());
        assertNotNull(live.eta_seconds());
        assertTrue(live.distance_km() > 0);

        var timeline = tools.getOrderTimelineAndDelay(orderId.toString());
        assertTrue(timeline.found());
        assertEquals(DelayReason.ON_TIME, timeline.delay_reason());

        assertEquals(0, repoCalls.get(), "Primed cache must avoid re-querying orders");
        assertEquals(0, offerStatsCalls.get(), "Primed cache must avoid re-querying dispatch_offers");
        assertEquals(0, liveMetaCalls.get(), "Primed cache must avoid re-querying Redis");
        assertEquals(List.of("getOrderStatus", "getLiveLocationAndEta", "getOrderTimelineAndDelay"), tools.getToolsUsed());
    }

    @Test
    void handlesUnassignedRiderMissingMetaAndPickedUpSingleLegEta() {
        storedOrder = Optional.of(projection(OrderStatus.READY, null));
        var unassigned = tools.getLiveLocationAndEta(orderId.toString());
        assertTrue(unassigned.found());
        assertFalse(unassigned.rider_assigned());
        assertNull(unassigned.eta_seconds());

        UUID order2 = UUID.randomUUID();
        OrderSupportProjection noMeta = new OrderSupportProjection(
                order2, customerId, restaurantId, "Diner", riderId, OrderStatus.PICKED_UP, PaymentStatus.SUCCEEDED,
                new BigDecimal("15.00"), 12.97, 77.59, 12.99, 77.61, null,
                Instant.now(), Instant.now(), Instant.now(), Instant.now(), Instant.now(), Instant.now(), null, null, Instant.now()
        );
        tools.primeCache(order2, noMeta, new OfferStats(0, 0, 0, 0), Optional.empty());
        var missingMeta = tools.getLiveLocationAndEta(order2.toString());
        assertTrue(missingMeta.rider_assigned());
        assertFalse(missingMeta.rider_online());
        assertNull(missingMeta.eta_seconds());

        // Admin & assigned rider & restaurant access checks for PICKED_UP single-leg ETA.
        UUID order3 = UUID.randomUUID();
        OrderSupportProjection pickedUp = new OrderSupportProjection(
                order3, customerId, restaurantId, "Diner", riderId, OrderStatus.PICKED_UP, PaymentStatus.SUCCEEDED,
                new BigDecimal("15.00"), 12.97, 77.59, 12.99, 77.61, null,
                Instant.now(), Instant.now(), Instant.now(), Instant.now(), Instant.now(), Instant.now(), null, null, Instant.now()
        );
        LiveRiderMeta online = new LiveRiderMeta(riderId, 12.975, 77.595, Instant.now().toEpochMilli(), true, 2, 1);
        tools.primeCache(order3, pickedUp, new OfferStats(1, 0, 0, 0), Optional.of(online));

        activeRole = Role.RESTAURANT;
        activeActorId = restaurantId;
        assertTrue(tools.getLiveLocationAndEta(order3.toString()).eta_seconds() > 0);

        activeRole = Role.RIDER;
        activeActorId = riderId;
        assertTrue(tools.getOrderStatus(order3.toString()).found());

        activeRole = Role.ADMIN;
        activeActorId = UUID.randomUUID();
        assertTrue(tools.getOrderTimelineAndDelay(order3.toString()).found());
    }

    private OrderSupportProjection projection(OrderStatus status, UUID assignedRider) {
        Instant now = Instant.now();
        return new OrderSupportProjection(
                orderId, customerId, restaurantId, "Test Kitchen", assignedRider,
                status, PaymentStatus.SUCCEEDED, new BigDecimal("22.50"),
                12.9716, 77.5946, 12.9900, 77.6100, null,
                now.minusSeconds(120), now.minusSeconds(110), now.minusSeconds(100),
                now.minusSeconds(60), assignedRider != null ? now.minusSeconds(30) : null,
                null, null, null, now
        );
    }
}
