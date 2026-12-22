package com.tomato.dtos;

import com.tomato.entities.DelayReason;
import com.tomato.entities.OrderStatus;
import com.tomato.entities.PaymentStatus;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class SupportDtos {

    private SupportDtos() {
    }

    public record SupportAskRequest(
            @NotNull UUID order_id,
            @NotBlank @Size(max = 500) String question
    ) {
    }

    public record SupportAskResponse(
            UUID order_id,
            String answer,
            OrderStatus status,
            PaymentStatus payment_status,
            Long eta_seconds,
            Instant eta_at,
            DelayReason delay_reason,
            String delay_explanation,
            List<String> tools_used,
            boolean ai_fallback
    ) {
    }

    public record DelayClassificationResponse(
            UUID order_id,
            DelayReason reason_code,
            String explanation,
            double minutes_delayed,
            Instant classified_at
    ) {
    }

    @RegisterForReflection
    public record OrderStatusToolResult(
            boolean found,
            String error,
            UUID order_id,
            OrderStatus status,
            PaymentStatus payment_status,
            String restaurant_name,
            boolean rider_assigned,
            UUID rider_id,
            Instant placed_at,
            Instant accepted_at,
            Instant ready_at,
            Instant assigned_at,
            Instant picked_up_at,
            Instant delivered_at,
            Instant cancelled_at,
            String cancel_reason
    ) {
    }

    @RegisterForReflection
    public record LiveLocationToolResult(
            boolean found,
            String error,
            UUID order_id,
            boolean rider_assigned,
            boolean rider_online,
            Double rider_lat,
            Double rider_lng,
            Long seconds_since_last_ping,
            Double distance_km,
            Long eta_seconds,
            Instant eta_at
    ) {
    }

    @RegisterForReflection
    public record OrderTimelineToolResult(
            boolean found,
            String error,
            UUID order_id,
            Long prep_wait_seconds,
            Long dispatch_wait_seconds,
            Long pickup_wait_seconds,
            Long transit_seconds,
            int total_offers,
            int expired_offers,
            int declined_offers,
            DelayReason delay_reason,
            String delay_explanation,
            double minutes_delayed
    ) {
    }
}
