package com.tomato.dtos;

import java.math.BigDecimal;
import java.util.UUID;

public final class PaymentDtos {

    private PaymentDtos() {
    }

    public record PaymentWebhookData(
            UUID order_id,
            BigDecimal amount
    ) {
    }

    public record PaymentWebhookEvent(
            String id,
            String type,
            PaymentWebhookData data
    ) {
    }

    public record PaymentWebhookAck(
            boolean received,
            boolean duplicate,
            String event_id,
            String status
    ) {
    }
}
