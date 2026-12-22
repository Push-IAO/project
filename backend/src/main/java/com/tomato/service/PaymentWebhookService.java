package com.tomato.service;

import com.tomato.advice.ApiException;
import com.tomato.config.TomatoConfig;
import com.tomato.dtos.OrderDtos.OrderTrackingEvent;
import com.tomato.dtos.PaymentDtos.PaymentWebhookAck;
import com.tomato.dtos.PaymentDtos.PaymentWebhookEvent;
import com.tomato.entities.OrderStatus;
import com.tomato.entities.OrderStatusHistoryEntity;
import com.tomato.entities.PaymentStatus;
import com.tomato.entities.Role;
import com.tomato.repositories.OrderRepository;
import com.tomato.repositories.OrderRepository.OrderPaymentView;
import com.tomato.repositories.OrderStatusHistoryRepository;
import com.tomato.repositories.PaymentEventRepository;
import com.tomato.utils.HmacVerifier;
import com.tomato.utils.JsonCodec;
import com.tomato.utils.UuidV7;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Single-transaction payment webhook processor (no nested REQUIRES_NEW holds).
 * Commits audit rows cleanly even when throwing ApiException on invalid/mismatched events.
 */
@ApplicationScoped
public class PaymentWebhookService {

    @Inject
    TomatoConfig config;

    @Inject
    PaymentEventRepository paymentEventRepository;

    @Inject
    OrderRepository orderRepository;

    @Inject
    OrderStatusHistoryRepository historyRepository;

    @Inject
    TrackingHubService trackingHub;

    @Inject
    JsonCodec json;

    public PaymentWebhookAck handleWebhook(String signatureHeader, byte[] rawBody) {
        Instant now = Instant.now();
        HmacVerifier.VerificationResult verification = HmacVerifier.verify(
                signatureHeader,
                rawBody,
                config.payments().webhookSecret(),
                now.getEpochSecond(),
                config.payments().maxSkewSeconds()
        );
        if (!verification.valid()) {
            throw ApiException.unauthorized("INVALID_SIGNATURE", verification.error());
        }

        PaymentWebhookEvent event = json.fromBytes(rawBody, PaymentWebhookEvent.class);
        if (event == null || event.id() == null || event.id().isBlank() || event.type() == null || event.type().isBlank()) {
            throw ApiException.badRequest("INVALID_WEBHOOK_PAYLOAD", "Webhook event must include id and type");
        }

        String payloadJson = new String(rawBody, StandardCharsets.UTF_8);
        Outcome outcome = processInSingleTx(event, verification.timestamp(), payloadJson, now);
        if (outcome.trackingEvent() != null) {
            trackingHub.publish(outcome.trackingEvent());
        }
        return outcome.ack();
    }

    private record Outcome(PaymentWebhookAck ack, OrderTrackingEvent trackingEvent) {
    }

    // dontRollbackOn=ApiException commits the single payment_events audit insert while zero order mutations happen on error paths.
    @Transactional(dontRollbackOn = ApiException.class)
    Outcome processInSingleTx(PaymentWebhookEvent event, long sigTimestamp, String payloadJson, Instant now) {
        UUID orderId = event.data() != null ? event.data().order_id() : null;
        BigDecimal amount = event.data() != null ? event.data().amount() : null;

        boolean isSucceeded = "payment.succeeded".equals(event.type());
        Optional<OrderPaymentView> orderOpt = (orderId != null) ? orderRepository.findPaymentView(orderId) : Optional.empty();
        UUID fkOrderId = orderOpt.isPresent() ? orderId : null;

        String finalStatus;
        ApiException errorToThrow = null;

        if (!isSucceeded) {
            finalStatus = "IGNORED";
        } else if (orderId == null || amount == null) {
            finalStatus = "INVALID_DATA";
            errorToThrow = ApiException.badRequest("INVALID_PAYMENT_DATA", "payment.succeeded requires data.order_id and data.amount");
        } else if (orderOpt.isEmpty()) {
            finalStatus = "ORDER_NOT_FOUND";
            errorToThrow = ApiException.notFound("ORDER_NOT_FOUND", "Order not found for payment webhook");
        } else if (amount.compareTo(orderOpt.get().total()) != 0) {
            finalStatus = "AMOUNT_MISMATCH";
            errorToThrow = ApiException.conflict("AMOUNT_MISMATCH",
                    "Payment amount " + amount + " does not match order total " + orderOpt.get().total());
        } else {
            finalStatus = "PROCESSED";
        }

        // Single INSERT writes final status directly (no follow-up UPDATE payment_events needed).
        boolean inserted = paymentEventRepository.insertIfAbsent(
                UuidV7.next(), event.id(), event.type(), fkOrderId, amount, sigTimestamp, payloadJson, finalStatus, now
        );
        if (!inserted) {
            return new Outcome(new PaymentWebhookAck(true, true, event.id(), "DUPLICATE"), null);
        }

        if (errorToThrow != null) {
            throw errorToThrow;
        }
        if (!isSucceeded) {
            return new Outcome(new PaymentWebhookAck(true, false, event.id(), "IGNORED"), null);
        }

        OrderPaymentView order = orderOpt.get();
        OrderStatus resultingStatus = order.status();
        if (order.paymentStatus() != PaymentStatus.SUCCEEDED) {
            boolean updated = orderRepository.atomicMarkPaymentSucceeded(order.id(), now);
            if (updated && order.status() == OrderStatus.PLACED) {
                resultingStatus = OrderStatus.ACCEPTED;
                OrderStatusHistoryEntity entry = new OrderStatusHistoryEntity();
                entry.id = UuidV7.next();
                entry.orderId = order.id();
                entry.fromStatus = OrderStatus.PLACED;
                entry.toStatus = OrderStatus.ACCEPTED;
                entry.actorRole = Role.ADMIN;
                entry.reason = "payment_succeeded";
                entry.createdAt = now;
                historyRepository.persist(entry);
            }
        }

        OrderTrackingEvent tracking = new OrderTrackingEvent(
                "status", order.id(), resultingStatus, PaymentStatus.SUCCEEDED,
                order.riderId(), null, null, null, null, null, now
        );
        return new Outcome(new PaymentWebhookAck(true, false, event.id(), "PROCESSED"), tracking);
    }
}
