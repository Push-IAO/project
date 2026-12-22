package com.tomato.dtos;

import io.quarkus.runtime.annotations.RegisterForReflection;

import java.math.BigDecimal;
import java.util.UUID;

public final class PaymentDtos {

    private PaymentDtos() {
    }

    @RegisterForReflection
    public record PaymentWebhookData(
            UUID order_id,
            BigDecimal amount
    ) {
    }

    @RegisterForReflection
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
