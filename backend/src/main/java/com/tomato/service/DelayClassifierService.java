package com.tomato.service;

import com.tomato.config.TomatoConfig;
import com.tomato.dtos.RiderDtos.LiveRiderMeta;
import com.tomato.entities.DelayReason;
import com.tomato.entities.OrderStatus;
import com.tomato.entities.PaymentStatus;
import com.tomato.repositories.DelayClassificationRepository;
import com.tomato.repositories.DispatchOfferRepository.OfferStats;
import com.tomato.repositories.OrderRepository.OrderSupportProjection;
import com.tomato.utils.EtaCalculator;
import com.tomato.utils.UuidV7;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Deterministic, rule-based delay classifier over real order timestamps, offer stats, and rider freshness.
 * Zero LLM hallucination risk—used both by AI support tools and the ops delay endpoint.
 */
@ApplicationScoped
public class DelayClassifierService {

    public record Classification(
            DelayReason reason,
            String explanation,
            double minutesDelayed,
            Long prepWaitSeconds,
            Long dispatchWaitSeconds,
            Long pickupWaitSeconds,
            Long transitSeconds
    ) {
    }

    @Inject
    TomatoConfig config;

    @Inject
    DelayClassificationRepository delayRepo;

    public Classification classify(
            OrderSupportProjection order,
            OfferStats offers,
            Optional<LiveRiderMeta> riderMeta,
            Instant now
    ) {
        Long prepWait = secondsBetween(order.acceptedAt(), order.readyAt(), order.status() == OrderStatus.ACCEPTED ? now : null);
        Long dispatchWait = secondsBetween(order.readyAt(), order.assignedAt(), order.status() == OrderStatus.READY && order.riderId() == null ? now : null);
        Long pickupWait = secondsBetween(order.assignedAt(), order.pickedUpAt(), order.status() == OrderStatus.READY && order.riderId() != null ? now : null);
        Long transit = secondsBetween(order.pickedUpAt(), order.deliveredAt(), order.status() == OrderStatus.PICKED_UP ? now : null);

        if (order.status() == OrderStatus.CANCELLED) {
            String reason = order.cancelReason() != null && !order.cancelReason().isBlank()
                    ? "Order was cancelled: " + order.cancelReason()
                    : "Order was cancelled.";
            return new Classification(DelayReason.CANCELLED, reason, 0.0, prepWait, dispatchWait, pickupWait, transit);
        }

        long prepThreshold = config.dispatch().prepDelayThresholdSeconds();
        long dispatchThreshold = config.dispatch().dispatchDelayThresholdSeconds();
        long pickupThreshold = config.dispatch().pickupDelayThresholdSeconds();
        long stallThreshold = config.dispatch().riderStallThresholdSeconds();
        double transitMultiplier = config.dispatch().transitDelayMultiplier();

        if (order.status() == OrderStatus.PLACED && order.paymentStatus() != PaymentStatus.SUCCEEDED) {
            long wait = secondsBetween(order.placedAt(), now, now);
            double mins = round1(wait / 60.0);
            return new Classification(DelayReason.PAYMENT_PENDING,
                    "Waiting for payment confirmation before the restaurant can accept.",
                    mins, prepWait, dispatchWait, pickupWait, transit);
        }

        if (riderMeta.isPresent() && !order.status().isTerminal() && order.riderId() != null) {
            long silentSec = Math.max(0L, (now.toEpochMilli() - riderMeta.get().lastSeenMs()) / 1000L);
            if (!riderMeta.get().online() || silentSec > stallThreshold) {
                return new Classification(DelayReason.RIDER_OFFLINE_OR_STALLED,
                        "Assigned rider has been silent for " + silentSec + " seconds and appears offline.",
                        round1(silentSec / 60.0), prepWait, dispatchWait, pickupWait, transit);
            }
        }

        if (order.status() == OrderStatus.READY && order.riderId() == null) {
            long wait = dispatchWait != null ? dispatchWait : 0L;
            if (offers.expiredOffers() > 0 || offers.declinedOffers() > 0) {
                return new Classification(DelayReason.DISPATCH_TIMEOUT_RETRIES,
                        "Dispatch retried after " + offers.expiredOffers() + " expired and " + offers.declinedOffers() + " declined offer(s).",
                        round1(wait / 60.0), prepWait, dispatchWait, pickupWait, transit);
            }
            if (wait > dispatchThreshold) {
                return new Classification(DelayReason.DISPATCH_NO_RIDER,
                        "Order has been ready for " + round1(wait / 60.0) + " min waiting for an available rider.",
                        round1((wait - dispatchThreshold) / 60.0), prepWait, dispatchWait, pickupWait, transit);
            }
        }

        if (prepWait != null && prepWait > prepThreshold) {
            return new Classification(DelayReason.RESTAURANT_PREP_DELAY,
                    "Restaurant preparation took " + round1(prepWait / 60.0) + " min (threshold " + round1(prepThreshold / 60.0) + " min).",
                    round1((prepWait - prepThreshold) / 60.0), prepWait, dispatchWait, pickupWait, transit);
        }

        if (pickupWait != null && pickupWait > pickupThreshold) {
            return new Classification(DelayReason.PICKUP_DELAY,
                    "Rider pickup wait reached " + round1(pickupWait / 60.0) + " min after assignment.",
                    round1((pickupWait - pickupThreshold) / 60.0), prepWait, dispatchWait, pickupWait, transit);
        }

        if (transit != null) {
            long expectedSec = EtaCalculator.estimateSingleLeg(
                    order.pickupLat(), order.pickupLng(),
                    order.dropoffLat(), order.dropoffLng(),
                    config.dispatch().avgSpeedKmh(),
                    config.dispatch().roadFactor(),
                    now
            ).etaSeconds();
            long threshold = Math.max(300L, Math.round(expectedSec * transitMultiplier));
            if (transit > threshold) {
                return new Classification(DelayReason.TRANSIT_DELAY,
                        "Delivery transit time (" + round1(transit / 60.0) + " min) exceeded expected threshold (" + round1(threshold / 60.0) + " min).",
                        round1((transit - expectedSec) / 60.0), prepWait, dispatchWait, pickupWait, transit);
            }
        }

        if (dispatchWait != null && dispatchWait > dispatchThreshold) {
            DelayReason reason = (offers.expiredOffers() > 0 || offers.declinedOffers() > 0)
                    ? DelayReason.DISPATCH_TIMEOUT_RETRIES
                    : DelayReason.DISPATCH_NO_RIDER;
            return new Classification(reason,
                    "Dispatch assignment took " + round1(dispatchWait / 60.0) + " min.",
                    round1((dispatchWait - dispatchThreshold) / 60.0), prepWait, dispatchWait, pickupWait, transit);
        }

        return new Classification(DelayReason.ON_TIME,
                "Order is progressing within normal SLA thresholds.",
                0.0, prepWait, dispatchWait, pickupWait, transit);
    }

    @Transactional
    public void persistClassification(java.util.UUID orderId, Classification c, Instant now) {
        delayRepo.upsert(UuidV7.next(), orderId, c.reason(), c.explanation(), c.minutesDelayed(), now);
    }

    private static Long secondsBetween(Instant start, Instant end, Instant fallbackEnd) {
        if (start == null) {
            return null;
        }
        Instant target = end != null ? end : fallbackEnd;
        if (target == null) {
            return null;
        }
        return Math.max(0L, Duration.between(start, target).getSeconds());
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }
}
