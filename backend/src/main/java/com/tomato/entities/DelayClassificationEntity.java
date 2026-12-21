package com.tomato.entities;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "delay_classifications")
public class DelayClassificationEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    public UUID id;

    @Column(name = "order_id", nullable = false, unique = true)
    public UUID orderId;

    @Enumerated(EnumType.STRING)
    @Column(name = "reason_code", nullable = false, length = 64)
    public DelayReason reasonCode;

    @Column(name = "explanation", nullable = false, columnDefinition = "text")
    public String explanation;

    @Column(name = "minutes_delayed", nullable = false)
    public double minutesDelayed;

    @Column(name = "classified_at", nullable = false)
    public Instant classifiedAt;
}
