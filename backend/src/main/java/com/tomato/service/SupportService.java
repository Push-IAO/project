package com.tomato.service;

import com.tomato.advice.ApiException;
import com.tomato.config.TomatoConfig;
import com.tomato.dtos.RiderDtos.LiveRiderMeta;
import com.tomato.dtos.SupportDtos.DelayClassificationResponse;
import com.tomato.dtos.SupportDtos.SupportAskRequest;
import com.tomato.dtos.SupportDtos.SupportAskResponse;
import com.tomato.entities.DelayReason;
import com.tomato.entities.OrderStatus;
import com.tomato.entities.Role;
import com.tomato.filter.CurrentActor;
import com.tomato.repositories.DelayClassificationRepository;
import com.tomato.repositories.DispatchOfferRepository;
import com.tomato.repositories.OrderRepository;
import com.tomato.repositories.OrderRepository.OrderSupportProjection;
import com.tomato.service.DelayClassifierService.Classification;
import com.tomato.utils.EtaCalculator;
import com.tomato.utils.EtaCalculator.EtaEstimate;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@ApplicationScoped
public class SupportService {

    private static final Logger LOG = Logger.getLogger(SupportService.class);

    @Inject
    OrderRepository orderRepository;

    @Inject
    DispatchOfferRepository offerRepository;

    @Inject
    DelayClassificationRepository delayRepo;

    @Inject
    RiderLocationService locationService;

    @Inject
    DelayClassifierService delayClassifier;

    @Inject
    OrderSupportAiService aiService;

    @Inject
    OrderSupportTools supportTools;

    @Inject
    CurrentActor currentActor;

    @Inject
    TomatoConfig config;

    public SupportAskResponse ask(SupportAskRequest req) {
        UUID orderId = req.order_id();
        OrderSupportProjection order = orderRepository.findSupportProjection(orderId)
                .orElseThrow(() -> ApiException.notFound("ORDER_NOT_FOUND", "Order not found"));

        assertCanAccess(order);

        Instant now = Instant.now();
        DispatchOfferRepository.OfferStats stats = offerRepository.findStatsByOrderId(orderId);
        Optional<LiveRiderMeta> riderMeta = order.riderId() != null
                ? locationService.getLiveMeta(order.riderId())
                : Optional.empty();
        Classification classification = delayClassifier.classify(order, stats, riderMeta, now);
        supportTools.primeCache(orderId, order, stats, riderMeta);

        if (classification.reason() != DelayReason.ON_TIME && classification.reason() != DelayReason.CANCELLED) {
            delayClassifier.persistClassification(orderId, classification, now);
        }

        EtaEstimate eta = computeEta(order, riderMeta, now);
        boolean aiFallback = false;
        String answer;
        List<String> toolsUsed;

        try {
            answer = aiService.ask(orderId.toString(), req.question());
            toolsUsed = supportTools.getToolsUsed();
            if (toolsUsed.isEmpty() || answer == null || answer.isBlank()) {
                // Guarantee tool-grounded facts if the model skipped tool invocation.
                aiFallback = true;
                answer = buildDeterministicAnswer(order, riderMeta, eta, classification);
                toolsUsed = List.of("getOrderStatus", "getLiveLocationAndEta", "getOrderTimelineAndDelay");
            }
        } catch (RuntimeException e) {
            LOG.warnf("AI support call failed for order %s, using tool-grounded fallback: %s", orderId, e.getMessage());
            aiFallback = true;
            answer = buildDeterministicAnswer(order, riderMeta, eta, classification);
            toolsUsed = List.of("getOrderStatus", "getLiveLocationAndEta", "getOrderTimelineAndDelay");
        }

        return new SupportAskResponse(
                orderId,
                answer,
                order.status(),
                order.paymentStatus(),
                eta != null ? eta.etaSeconds() : null,
                eta != null ? eta.etaAt() : null,
                classification.reason(),
                classification.explanation(),
                toolsUsed,
                aiFallback
        );
    }

    public List<DelayClassificationResponse> listRecentDelays(int limit) {
        if (currentActor.role() != Role.ADMIN) {
            throw ApiException.forbidden("FORBIDDEN", "Only admins can view ops delay classifications");
        }
        return delayRepo.findRecent(limit).stream()
                .map(d -> new DelayClassificationResponse(d.orderId, d.reasonCode, d.explanation, d.minutesDelayed, d.classifiedAt))
                .toList();
    }

    private String buildDeterministicAnswer(
            OrderSupportProjection order,
            Optional<LiveRiderMeta> riderMeta,
            EtaEstimate eta,
            Classification c
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append("Order ").append(order.orderId())
                .append(" is currently ").append(order.status())
                .append(" (payment: ").append(order.paymentStatus()).append(").");
        if (order.riderId() != null && riderMeta.isPresent()) {
            LiveRiderMeta m = riderMeta.get();
            sb.append(" Rider is ").append(m.online() ? "online" : "offline");
            if (eta != null) {
                long mins = Math.max(1L, Math.round(eta.etaSeconds() / 60.0));
                sb.append(" with an estimated ETA of ").append(mins).append(" min (").append(eta.etaSeconds()).append(" s).");
            } else {
                sb.append(".");
            }
        } else if (order.status() == OrderStatus.READY) {
            sb.append(" No rider is assigned yet.");
        }
        sb.append(" Delay status: ").append(c.reason()).append(" — ").append(c.explanation());
        return sb.toString();
    }

    private EtaEstimate computeEta(OrderSupportProjection order, Optional<LiveRiderMeta> riderMeta, Instant now) {
        if (order.status().isTerminal() || riderMeta.isEmpty()) {
            return null;
        }
        LiveRiderMeta m = riderMeta.get();
        if (order.status() == OrderStatus.READY) {
            return EtaCalculator.estimatePickupAndDropoff(m.lat(), m.lng(), order.pickupLat(), order.pickupLng(),
                    order.dropoffLat(), order.dropoffLng(), config.dispatch().avgSpeedKmh(), config.dispatch().roadFactor(), now);
        }
        if (order.status() == OrderStatus.PICKED_UP) {
            return EtaCalculator.estimateSingleLeg(m.lat(), m.lng(), order.dropoffLat(), order.dropoffLng(),
                    config.dispatch().avgSpeedKmh(), config.dispatch().roadFactor(), now);
        }
        return null;
    }

    private void assertCanAccess(OrderSupportProjection order) {
        Role role = currentActor.role();
        UUID actorId = currentActor.actorId();
        boolean allowed = switch (role) {
            case ADMIN -> true;
            case CUSTOMER -> order.customerId().equals(actorId);
            case RESTAURANT -> order.restaurantId().equals(actorId);
            case RIDER -> actorId.equals(order.riderId());
        };
        if (!allowed) {
            throw ApiException.forbidden("FORBIDDEN", "You do not have access to this order");
        }
    }
}
