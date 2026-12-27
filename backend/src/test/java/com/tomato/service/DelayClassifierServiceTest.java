package com.tomato.service;

import com.tomato.config.TomatoConfig;
import com.tomato.dtos.RiderDtos.LiveRiderMeta;
import com.tomato.entities.DelayReason;
import com.tomato.entities.OrderStatus;
import com.tomato.entities.PaymentStatus;
import com.tomato.repositories.DispatchOfferRepository.OfferStats;
import com.tomato.repositories.OrderRepository.OrderSupportProjection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DelayClassifierServiceTest {

    private DelayClassifierService classifier;

    @BeforeEach
    void setup() {
        classifier = new DelayClassifierService();
        classifier.config = stubConfig();
    }

    @Test
    void classifiesPaymentPending() {
        Instant now = Instant.now();
        OrderSupportProjection p = order(OrderStatus.PLACED, PaymentStatus.PENDING, null, null,
                now.minusSeconds(300), null, null, null, null, null, null);
        var res = classifier.classify(p, new OfferStats(0, 0, 0, 0), Optional.empty(), now);
        assertEquals(DelayReason.PAYMENT_PENDING, res.reason());
        assertTrue(res.minutesDelayed() >= 4.9);
    }

    @Test
    void classifiesCancelledWithAndWithoutReason() {
        Instant now = Instant.now();
        OrderSupportProjection withReason = order(OrderStatus.CANCELLED, PaymentStatus.SUCCEEDED, null, "Out of stock",
                now.minusSeconds(300), now.minusSeconds(200), null, null, null, null, now);
        var r1 = classifier.classify(withReason, new OfferStats(0, 0, 0, 0), Optional.empty(), now);
        assertEquals(DelayReason.CANCELLED, r1.reason());
        assertTrue(r1.explanation().contains("Out of stock"));

        OrderSupportProjection noReason = order(OrderStatus.CANCELLED, PaymentStatus.PENDING, null, "   ",
                now.minusSeconds(300), null, null, null, null, null, now);
        var r2 = classifier.classify(noReason, new OfferStats(0, 0, 0, 0), Optional.empty(), now);
        assertEquals(DelayReason.CANCELLED, r2.reason());
        assertEquals("Order was cancelled.", r2.explanation());
    }

    @Test
    void classifiesDispatchNoRiderAndTimeoutRetries() {
        Instant now = Instant.now();
        OrderSupportProjection p = order(OrderStatus.READY, PaymentStatus.SUCCEEDED, null, null,
                now.minusSeconds(600), now.minusSeconds(500), now.minusSeconds(200), null, null, null, null);
        assertEquals(DelayReason.DISPATCH_TIMEOUT_RETRIES,
                classifier.classify(p, new OfferStats(3, 2, 1, 0), Optional.empty(), now).reason());
        assertEquals(DelayReason.DISPATCH_NO_RIDER,
                classifier.classify(p, new OfferStats(0, 0, 0, 0), Optional.empty(), now).reason());
    }

    @Test
    void classifiesRiderOfflineAndFreshOnlineRider() {
        Instant now = Instant.now();
        UUID riderId = UUID.randomUUID();
        OrderSupportProjection p = order(OrderStatus.PICKED_UP, PaymentStatus.SUCCEEDED, riderId, null,
                now.minusSeconds(900), now.minusSeconds(800), now.minusSeconds(500), now.minusSeconds(400), now.minusSeconds(300), null, null);
        LiveRiderMeta staleRider = new LiveRiderMeta(riderId, 12.97, 77.59, now.minusSeconds(120).toEpochMilli(), false, 2, 1);
        assertEquals(DelayReason.RIDER_OFFLINE_OR_STALLED,
                classifier.classify(p, new OfferStats(1, 0, 0, 0), Optional.of(staleRider), now).reason());

        LiveRiderMeta freshRider = new LiveRiderMeta(riderId, 12.97, 77.59, now.minusSeconds(5).toEpochMilli(), true, 2, 1);
        assertEquals(DelayReason.ON_TIME,
                classifier.classify(p, new OfferStats(1, 0, 0, 0), Optional.of(freshRider), now).reason());
    }

    @Test
    void classifiesRestaurantPrepPickupAndTransitDelays() {
        Instant now = Instant.now();
        UUID riderId = UUID.randomUUID();

        OrderSupportProjection prep = order(OrderStatus.ACCEPTED, PaymentStatus.SUCCEEDED, null, null,
                now.minusSeconds(1500), now.minusSeconds(1200), null, null, null, null, null);
        assertEquals(DelayReason.RESTAURANT_PREP_DELAY,
                classifier.classify(prep, new OfferStats(0, 0, 0, 0), Optional.empty(), now).reason());

        OrderSupportProjection pickup = order(OrderStatus.READY, PaymentStatus.SUCCEEDED, riderId, null,
                now.minusSeconds(1500), now.minusSeconds(1400), now.minusSeconds(1200), now.minusSeconds(900), null, null, null);
        assertEquals(DelayReason.PICKUP_DELAY,
                classifier.classify(pickup, new OfferStats(1, 0, 0, 0), Optional.empty(), now).reason());

        OrderSupportProjection transit = order(OrderStatus.PICKED_UP, PaymentStatus.SUCCEEDED, riderId, null,
                now.minusSeconds(3000), now.minusSeconds(2900), now.minusSeconds(2700), now.minusSeconds(2600), now.minusSeconds(2400), null, null);
        assertEquals(DelayReason.TRANSIT_DELAY,
                classifier.classify(transit, new OfferStats(1, 0, 0, 0), Optional.empty(), now).reason());
    }

    @Test
    void classifiesPostAssignmentDispatchDelaysAndOnTime() {
        Instant now = Instant.now();
        UUID riderId = UUID.randomUUID();

        OrderSupportProjection postRetry = order(OrderStatus.DELIVERED, PaymentStatus.SUCCEEDED, riderId, null,
                now.minusSeconds(1200), now.minusSeconds(1100), now.minusSeconds(900), now.minusSeconds(600), now.minusSeconds(500), now.minusSeconds(100), null);
        assertEquals(DelayReason.DISPATCH_TIMEOUT_RETRIES,
                classifier.classify(postRetry, new OfferStats(2, 1, 0, 0), Optional.empty(), now).reason());
        assertEquals(DelayReason.DISPATCH_NO_RIDER,
                classifier.classify(postRetry, new OfferStats(1, 0, 0, 0), Optional.empty(), now).reason());

        OrderSupportProjection onTime = order(OrderStatus.ACCEPTED, PaymentStatus.SUCCEEDED, null, null,
                now.minusSeconds(120), now.minusSeconds(60), null, null, null, null, null);
        assertEquals(DelayReason.ON_TIME,
                classifier.classify(onTime, new OfferStats(0, 0, 0, 0), Optional.empty(), now).reason());
    }

    private static OrderSupportProjection order(
            OrderStatus status, PaymentStatus pay, UUID riderId, String cancelReason,
            Instant placed, Instant accepted, Instant ready,
            Instant assigned, Instant pickedUp, Instant delivered, Instant cancelled
    ) {
        return new OrderSupportProjection(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "Test Diner",
                riderId, status, pay, new BigDecimal("19.99"),
                12.9716, 77.5946, 12.9900, 77.6200, cancelReason,
                placed, pay == PaymentStatus.SUCCEEDED ? placed : null,
                accepted, ready, assigned, pickedUp, delivered, cancelled, Instant.now()
        );
    }

    static TomatoConfig stubConfig() {
        return new TomatoConfig() {
            @Override public JwtConfig jwt() { return null; }
            @Override public PaymentsConfig payments() { return null; }
            @Override public EvalConfig eval() { return null; }
            @Override public BatchingConfig batching() { return null; }
            @Override public SurgeConfig surge() { return null; }
            @Override public RateLimitConfig rateLimit() { return null; }
            @Override public AiConfig ai() { return null; }
            @Override
            public DispatchConfig dispatch() {
                return new DispatchConfig() {
                    @Override public int offerTtlSeconds() { return 30; }
                    @Override public int riderOfflineSeconds() { return 60; }
                    @Override public List<Double> radiiKm() { return List.of(3.0, 6.0, 10.0, 20.0); }
                    @Override public double avgSpeedKmh() { return 25.0; }
                    @Override public double roadFactor() { return 1.35; }
                    @Override public int maxAttempts() { return 10; }
                    @Override public long prepDelayThresholdSeconds() { return 900; }
                    @Override public long dispatchDelayThresholdSeconds() { return 120; }
                    @Override public long pickupDelayThresholdSeconds() { return 600; }
                    @Override public long riderStallThresholdSeconds() { return 60; }
                    @Override public double transitDelayMultiplier() { return 1.5; }
                    @Override public boolean workerEnabled() { return false; }
                    @Override public int workerConcurrency() { return 4; }
                    @Override public long streamMaxLen() { return 2_000; }
                    @Override public long dlqMaxLen() { return 500; }
                    @Override public int maxCandidatesPerRadius() { return 200; }
                    @Override public int triedTtlSeconds() { return 300; }
                    @Override public int reconcileStuckAfterSeconds() { return 20; }
                    @Override public int reconcileBatchSize() { return 50; }
                    @Override public int reconcileCooldownSeconds() { return 60; }
                    @Override public int reconcileMaxAgeSeconds() { return 1800; }
                    @Override public boolean hygieneEnabled() { return true; }
                    @Override public int hygieneSoftThresholdPercent() { return 70; }
                    @Override public int hygieneHardThresholdPercent() { return 85; }
                    @Override public int hygieneMaxScanKeys() { return 1000; }
                    @Override public int riderMetaTtlSeconds() { return 3600; }
                    @Override public int idempotencyTtlSeconds() { return 3600; }
                    @Override public int assignedTtlSeconds() { return 3600; }
                };
            }
        };
    }
}
