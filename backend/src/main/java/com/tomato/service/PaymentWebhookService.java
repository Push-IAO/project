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

    @Transactional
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
        java.math.BigDecimal amount = event.data() != null ? event.data().amount() : null;
        String payloadJson = new String(rawBody, StandardCharsets.UTF_8);

        // Idempotent event insert: duplicate deliveries return 200 OK without reprocessing.
        boolean inserted = paymentEventRepository.insertIfAbsent(
                UuidV7.next(),
                event.id(),
                event.type(),
                orderId,
                amount,
                verification.timestamp(),
                payloadJson,
                "RECEIVED",
                now
        );
        if (!inserted) {
            return new PaymentWebhookAck(true, true, event.id(), "DUPLICATE");
        }

        if ("payment.succeeded".equals(event.type())) {
            if (orderId == null || amount == null) {
                paymentEventRepository.updateStatusByEventId(event.id(), "INVALID_DATA");
                throw ApiException.badRequest("INVALID_PAYMENT_DATA", "payment.succeeded requires data.order_id and data.amount");
            }
            OrderEntity order = orderRepository.findByIdOptional(orderId)
                    .orElseThrow(() -> ApiException.notFound("ORDER_NOT_FOUND", "Order not found for payment webhook"));
            if (amount.compareTo(order.total) != 0) {
                paymentEventRepository.updateStatusByEventId(event.id(), "AMOUNT_MISMATCH");
                throw ApiException.conflict("AMOUNT_MISMATCH",
                        "Payment amount " + amount + " does not match order total " + order.total);
            }
            orderRepository.atomicMarkPaymentSucceeded(orderId, now);
            paymentEventRepository.updateStatusByEventId(event.id(), "PROCESSED");

            trackingHub.publish(new OrderTrackingEvent(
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
            ));
            return new PaymentWebhookAck(true, false, event.id(), "PROCESSED");
        }

        paymentEventRepository.updateStatusByEventId(event.id(), "IGNORED");
        return new PaymentWebhookAck(true, false, event.id(), "IGNORED");
    }
}
