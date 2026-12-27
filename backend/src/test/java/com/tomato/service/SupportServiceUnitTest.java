package com.tomato.service;

import com.tomato.advice.ApiException;
import com.tomato.dtos.RiderDtos.LiveRiderMeta;
import com.tomato.dtos.SupportDtos.SupportAskRequest;
import com.tomato.entities.DelayReason;
import com.tomato.entities.OrderStatus;
import com.tomato.entities.PaymentStatus;
import com.tomato.entities.Role;
import com.tomato.filter.CurrentActor;
import com.tomato.repositories.DispatchOfferRepository;
import com.tomato.repositories.DispatchOfferRepository.OfferStats;
import com.tomato.repositories.OrderRepository;
import com.tomato.repositories.OrderRepository.OrderSupportProjection;
import com.tomato.service.DelayClassifierService.Classification;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SupportServiceUnitTest {

    private static OrderSupportProjection sampleOrder(UUID orderId, UUID custId, UUID restId, UUID riderId, OrderStatus status) {
        Instant now = Instant.now();
        return new OrderSupportProjection(
                orderId, custId, restId, "Spice Kitchen", riderId,
                status, PaymentStatus.SUCCEEDED, new BigDecimal("29.00"),
                12.97, 77.59, 12.99, 77.61, null,
                now.minusSeconds(600), now.minusSeconds(580), now.minusSeconds(550),
                now.minusSeconds(200), riderId != null ? now.minusSeconds(150) : null,
                null, null, null, now
        );
    }

    private static CurrentActor actor(UUID id, Role role) {
        return new CurrentActor() {
            @Override public UUID actorId() { return id; }
            @Override public Role role() { return role; }
        };
    }

    private static SupportService baseService(OrderSupportProjection order, CurrentActor current, AiCallGuard guard, OrderSupportAiService ai, OrderSupportTools tools) {
        SupportService svc = new SupportService();
        svc.config = DelayClassifierServiceTest.stubConfig();
        svc.currentActor = current;
        svc.aiGuard = guard;
        svc.aiService = ai;
        svc.supportTools = tools;
        svc.orderRepository = new OrderRepository() {
            @Override
            public Optional<OrderSupportProjection> findSupportProjection(UUID oid) {
                return Optional.ofNullable(order);
            }
        };
        svc.offerRepository = new DispatchOfferRepository() {
            @Override
            public OfferStats findStatsByOrderId(UUID oid) {
                return new OfferStats(1, 0, 0, 0);
            }
        };
        svc.locationService = new RiderLocationService() {
            @Override
            public Optional<LiveRiderMeta> getLiveMeta(UUID rid) {
                return Optional.of(new LiveRiderMeta(rid, 12.975, 77.595, System.currentTimeMillis(), true, 2, 1));
            }
        };
        svc.delayClassifier = new DelayClassifierService() {
            @Override
            public Classification classify(OrderSupportProjection o, OfferStats stats, Optional<LiveRiderMeta> rm, Instant now) {
                return new Classification(DelayReason.ON_TIME, "On track", 0.0, null, null, null, null);
            }
            @Override
            public void persistClassification(UUID oid, Classification c, Instant now) {
            }
        };
        return svc;
    }

    @Test
    void askReturns404WhenOrderMissingAnd403ForUnrelatedCustomer() {
        UUID orderId = UUID.randomUUID();
        SupportService missing = baseService(null, actor(UUID.randomUUID(), Role.CUSTOMER), null, null, null);
        ApiException nf = assertThrows(ApiException.class, () -> missing.ask(new SupportAskRequest(orderId, "Where is it?")));
        assertEquals(404, nf.getStatus());

        OrderSupportProjection proj = sampleOrder(orderId, UUID.randomUUID(), UUID.randomUUID(), null, OrderStatus.READY);
        SupportService denied = baseService(proj, actor(UUID.randomUUID(), Role.CUSTOMER), null, null, null);
        ApiException fb = assertThrows(ApiException.class, () -> denied.ask(new SupportAskRequest(orderId, "Where is it?")));
        assertEquals(403, fb.getStatus());
    }

    @Test
    void askUsesDeterministicFallbackWhenAiGuardBlocks() {
        UUID orderId = UUID.randomUUID();
        UUID custId = UUID.randomUUID();
        OrderSupportProjection proj = sampleOrder(orderId, custId, UUID.randomUUID(), UUID.randomUUID(), OrderStatus.READY);
        AiCallGuard disabledGuard = new AiCallGuard();
        disabledGuard.configure(false, 2, 3, 60, System::currentTimeMillis);
        OrderSupportTools tools = new OrderSupportTools() {
            @Override public void primeCache(UUID oid, OrderSupportProjection o, OfferStats s, Optional<LiveRiderMeta> rm) {}
        };
        SupportService svc = baseService(proj, actor(custId, Role.CUSTOMER), disabledGuard, null, tools);

        var resp = svc.ask(new SupportAskRequest(orderId, "Where is my order?"));
        assertTrue(resp.ai_fallback());
        assertEquals(OrderStatus.READY, resp.status());
        assertTrue(resp.answer().contains("READY"));
        assertEquals(List.of("getOrderStatus", "getLiveLocationAndEta", "getOrderTimelineAndDelay"), resp.tools_used());
    }

    @Test
    void askUsesDeterministicFallbackWhenAiThrowsAndRecordsFailure() {
        UUID orderId = UUID.randomUUID();
        UUID custId = UUID.randomUUID();
        OrderSupportProjection proj = sampleOrder(orderId, custId, UUID.randomUUID(), null, OrderStatus.READY);
        AiCallGuard guard = new AiCallGuard();
        guard.configure(true, 2, 3, 60, System::currentTimeMillis);
        OrderSupportAiService failingAi = (oid, q) -> { throw new RuntimeException("429 quota exceeded"); };
        OrderSupportTools tools = new OrderSupportTools() {
            @Override public void primeCache(UUID oid, OrderSupportProjection o, OfferStats s, Optional<LiveRiderMeta> rm) {}
        };
        SupportService svc = baseService(proj, actor(custId, Role.CUSTOMER), guard, failingAi, tools);

        var resp = svc.ask(new SupportAskRequest(orderId, "Why is it late?"));
        assertTrue(resp.ai_fallback());
        assertEquals(AiCallGuard.Decision.CIRCUIT_OPEN, guard.tryAcquire().decision());
        assertTrue(resp.answer().contains("No rider is assigned yet"));
    }

    @Test
    void askUsesGroundedAiAnswerWhenToolsWereCalled() {
        UUID orderId = UUID.randomUUID();
        UUID custId = UUID.randomUUID();
        OrderSupportProjection proj = sampleOrder(orderId, custId, UUID.randomUUID(), UUID.randomUUID(), OrderStatus.READY);
        AiCallGuard guard = new AiCallGuard();
        guard.configure(true, 2, 3, 60, System::currentTimeMillis);
        OrderSupportAiService okAi = (oid, q) -> "Your order is READY and your rider is on the way.";
        OrderSupportTools tools = new OrderSupportTools() {
            @Override public void primeCache(UUID oid, OrderSupportProjection o, OfferStats s, Optional<LiveRiderMeta> rm) {}
            @Override public List<String> getToolsUsed() { return List.of("getOrderStatus"); }
        };
        SupportService svc = baseService(proj, actor(custId, Role.CUSTOMER), guard, okAi, tools);

        var resp = svc.ask(new SupportAskRequest(orderId, "Status?"));
        assertFalse(resp.ai_fallback());
        assertEquals("Your order is READY and your rider is on the way.", resp.answer());
        assertEquals(List.of("getOrderStatus"), resp.tools_used());
    }
}
