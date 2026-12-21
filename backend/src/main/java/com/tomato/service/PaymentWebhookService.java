package com.tomato.service;

import com.tomato.advice.ApiException;
import com.tomato.config.TomatoConfig;
import com.tomato.dtos.OrderDtos.OrderTrackingEvent;
import com.tomato.dtos.PaymentDtos.PaymentWebhookAck;
import com.tomato.dtos.PaymentDtos.PaymentWebhookEvent;
import com.tomato.entities.OrderEntity;
import com.tomato.entities.PaymentStatus;
import com.tomato.repositories.OrderRepository;
import com.tomato.repositories.PaymentEventRepository;
import com.tomato.utils.HmacVerifier;
import com.tomato.utils.JsonCodec;
import com.tomato.utils.UuidV7;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.transaction.Transactional.TxType;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

@ApplicationScoped
public class PaymentWebhookService {

    @Inject
    TomatoConfig config;

    @Inject
    PaymentEventRepository paymentEventRepository;

    @Inject
    OrderRepository orderRepository;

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

        UUID orderId = event.data() != null ? event.data().order_id() : null;
        BigDecimal amount = event.data() != null ? event.data().amount() : null;
        String payloadJson = new String(rawBody, StandardCharsets.UTF_8);

        // Check order existence before inserting FK column so unknown order_ids still keep an audit row and return 404.
        UUID fkOrderId = orderId;
        boolean orderMissing = false;
        if (orderId != null && orderRepository.count("id = ?1", orderId) == 0) {
            fkOrderId = null;
            orderMissing = true;
        }

        // Commit audit row in its own transaction so rejected events keep their audit trail.
        boolean inserted = recordReceivedEvent(event.id(), event.type(), fkOrderId, amount, verification.timestamp(), payloadJson, now);
        if (!inserted) {
            return new PaymentWebhookAck(true, true, event.id(), "DUPLICATE");
        }

        if (!"payment.succeeded".equals(event.type())) {
            markAuditStatus(event.id(), "IGNORED");
            return new PaymentWebhookAck(true, false, event.id(), "IGNORED");
        }

        if (orderId == null || amount == null) {
            markAuditStatus(event.id(), "INVALID_DATA");
            throw ApiException.badRequest("INVALID_PAYMENT_DATA", "payment.succeeded requires data.order_id and data.amount");
        }

        if (orderMissing) {
            markAuditStatus(event.id(), "ORDER_NOT_FOUND");
            throw ApiException.notFound("ORDER_NOT_FOUND", "Order not found for payment webhook");
        }

        OrderTrackingEvent trackingEvent = applyPaymentSuccess(event.id(), orderId, amount, now);
        trackingHub.publish(trackingEvent);
        return new PaymentWebhookAck(true, false, event.id(), "PROCESSED");
    }

    @Transactional(TxType.REQUIRES_NEW)
    boolean recordReceivedEvent(
            String eventId, String eventType, UUID orderId, BigDecimal amount,
            long sigTimestamp, String payloadJson, Instant now
    ) {
        return paymentEventRepository.insertIfAbsent(
                UuidV7.next(), eventId, eventType, orderId, amount, sigTimestamp, payloadJson, "RECEIVED", now
        );
    }

    @Transactional(TxType.REQUIRES_NEW)
    void markAuditStatus(String eventId, String status) {
        paymentEventRepository.updateStatusByEventId(eventId, status);
    }

    @Transactional
    OrderTrackingEvent applyPaymentSuccess(String eventId, UUID orderId, BigDecimal amount, Instant now) {
        OrderEntity order = orderRepository.findByIdOptional(orderId).orElse(null);
        if (order == null) {
            markAuditStatus(eventId, "ORDER_NOT_FOUND");
            throw ApiException.notFound("ORDER_NOT_FOUND", "Order not found for payment webhook");
        }
        if (amount.compareTo(order.total) != 0) {
            markAuditStatus(eventId, "AMOUNT_MISMATCH");
            throw ApiException.conflict("AMOUNT_MISMATCH",
                    "Payment amount " + amount + " does not match order total " + order.total);
        }
        orderRepository.atomicMarkPaymentSucceeded(orderId, now);
        paymentEventRepository.updateStatusByEventId(eventId, "PROCESSED");

        return new OrderTrackingEvent(
                "status",
                order.id,
                order.status,
                PaymentStatus.SUCCEEDED,
                order.riderId,
                null,
                null,
                null,
                null,
                null,
                now
        );
    }
}
