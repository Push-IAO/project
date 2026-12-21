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
        OrderSupportProjection p = order(OrderStatus.PLACED, PaymentStatus.PENDING, null,
                now.minusSeconds(300), null, null, null, null, null, null);
        var res = classifier.classify(p, new OfferStats(0, 0, 0, 0), Optional.empty(), now);
        assertEquals(DelayReason.PAYMENT_PENDING, res.reason());
    }

    @Test
    void classifiesDispatchTimeoutRetries() {
        Instant now = Instant.now();
        OrderSupportProjection p = order(OrderStatus.READY, PaymentStatus.SUCCEEDED, null,
                now.minusSeconds(600), now.minusSeconds(500), now.minusSeconds(200), null, null, null, null);
        var res = classifier.classify(p, new OfferStats(3, 2, 1, 0), Optional.empty(), now);
        assertEquals(DelayReason.DISPATCH_TIMEOUT_RETRIES, res.reason());
    }

    @Test
    void classifiesRiderOffline() {
        Instant now = Instant.now();
        UUID riderId = UUID.randomUUID();
        OrderSupportProjection p = order(OrderStatus.PICKED_UP, PaymentStatus.SUCCEEDED, riderId,
                now.minusSeconds(900), now.minusSeconds(800), now.minusSeconds(500), now.minusSeconds(400), now.minusSeconds(300), null, null);
        LiveRiderMeta staleRider = new LiveRiderMeta(riderId, 12.97, 77.59, now.minusSeconds(120).toEpochMilli(), false, 2, 1);
        var res = classifier.classify(p, new OfferStats(1, 0, 0, 0), Optional.of(staleRider), now);
        assertEquals(DelayReason.RIDER_OFFLINE_OR_STALLED, res.reason());
    }

    @Test
    void classifiesRestaurantPrepDelay() {
        Instant now = Instant.now();
        OrderSupportProjection p = order(OrderStatus.ACCEPTED, PaymentStatus.SUCCEEDED, null,
                now.minusSeconds(1500), now.minusSeconds(1200), null, null, null, null, null);
        var res = classifier.classify(p, new OfferStats(0, 0, 0, 0), Optional.empty(), now);
        assertEquals(DelayReason.RESTAURANT_PREP_DELAY, res.reason());
    }

    @Test
    void classifiesOnTime() {
        Instant now = Instant.now();
        OrderSupportProjection p = order(OrderStatus.ACCEPTED, PaymentStatus.SUCCEEDED, null,
                now.minusSeconds(120), now.minusSeconds(60), null, null, null, null, null);
        var res = classifier.classify(p, new OfferStats(0, 0, 0, 0), Optional.empty(), now);
        assertEquals(DelayReason.ON_TIME, res.reason());
    }

    private static OrderSupportProjection order(
            OrderStatus status, PaymentStatus pay, UUID riderId,
            Instant placed, Instant accepted, Instant ready,
            Instant assigned, Instant pickedUp, Instant delivered, Instant cancelled
    ) {
        return new OrderSupportProjection(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "Test Diner",
                riderId, status, pay, new BigDecimal("19.99"),
                12.9716, 77.5946, 12.9900, 77.6200, null,
                placed, pay == PaymentStatus.SUCCEEDED ? placed : null,
                accepted, ready, assigned, pickedUp, delivered, cancelled, Instant.now()
        );
    }

    private static TomatoConfig stubConfig() {
        return new TomatoConfig() {
            @Override
            public JwtConfig jwt() {
                return null;
            }

            @Override
            public PaymentsConfig payments() {
                return null;
            }

            @Override
            public EvalConfig eval() {
                return null;
            }

            @Override
            public DispatchConfig dispatch() {
                return new DispatchConfig() {
                    public int offerTtlSeconds() { return 30; }
                    public int riderOfflineSeconds() { return 60; }
                    public List<Double> radiiKm() { return List.of(3.0, 6.0, 10.0, 20.0); }
                    public double avgSpeedKmh() { return 25.0; }
                    public double roadFactor() { return 1.35; }
                    public int maxAttempts() { return 10; }
                    public long prepDelayThresholdSeconds() { return 900; }
                    public long dispatchDelayThresholdSeconds() { return 120; }
                    public long pickupDelayThresholdSeconds() { return 600; }
                    public long riderStallThresholdSeconds() { return 60; }
                    public double transitDelayMultiplier() { return 1.5; }
                    public boolean workerEnabled() { return false; }
                };
            }
        };
    }
}
