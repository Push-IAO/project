package com.tomato.entities;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "payment_events")
public class PaymentEventEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    public UUID id;

    @Column(name = "event_id", nullable = false, unique = true)
    public String eventId;

    @Column(name = "event_type", nullable = false, length = 128)
    public String eventType;

    @Column(name = "order_id")
    public UUID orderId;

    @Column(name = "amount", precision = 12, scale = 2)
    public BigDecimal amount;

    @Column(name = "signature_timestamp", nullable = false)
    public long signatureTimestamp;

    @Column(name = "payload_json", nullable = false, columnDefinition = "text")
    public String payloadJson;

    @Column(name = "status", nullable = false, length = 32)
    public String status;

    @Column(name = "processed_at", nullable = false)
    public Instant processedAt;
}
