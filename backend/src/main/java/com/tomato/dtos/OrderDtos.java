package com.tomato.dtos;

import com.tomato.entities.OrderStatus;
import com.tomato.entities.PaymentStatus;
import com.tomato.entities.Role;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class OrderDtos {

    private OrderDtos() {
    }

    public record OrderItemRequest(
            @NotBlank @Size(max = 255) String name,
            @Min(1) int quantity,
            @NotNull @DecimalMin("0.00") BigDecimal unit_price
    ) {
    }

    public record CreateOrderRequest(
            @NotNull UUID restaurant_id,
            @NotNull @DecimalMin("-90.0") @DecimalMax("90.0") Double dropoff_lat,
            @NotNull @DecimalMin("-180.0") @DecimalMax("180.0") Double dropoff_lng,
            @DecimalMin("-90.0") @DecimalMax("90.0") Double pickup_lat,
            @DecimalMin("-180.0") @DecimalMax("180.0") Double pickup_lng,
            @NotEmpty List<@Valid OrderItemRequest> items
    ) {
    }

    public record UpdateOrderStatusRequest(
            @NotNull OrderStatus status,
            @Size(max = 500) String reason
    ) {
    }

    public record OrderItemResponse(
            UUID id,
            String name,
            int quantity,
            BigDecimal unit_price,
            BigDecimal line_total
    ) {
    }

    public record OrderStatusHistoryDto(
            OrderStatus from_status,
            OrderStatus to_status,
            Role actor_role,
            String reason,
            Instant created_at
    ) {
    }

    public record LivePoint(Double lat, Double lng, Instant last_seen_at, boolean online) {
    }

    public record OrderResponse(
            UUID id,
            OrderStatus status,
            BigDecimal total,
            PaymentStatus payment_status,
            UUID customer_id,
            UUID restaurant_id,
            UUID rider_id,
            UUID batch_group_id,
            BigDecimal surge_multiplier,
            double pickup_lat,
            double pickup_lng,
            double dropoff_lat,
            double dropoff_lng,
            List<OrderItemResponse> items,
            LivePoint rider_location,
            Long eta_seconds,
            Instant eta_at,
            String cancel_reason,
            Instant placed_at,
            Instant paid_at,
            Instant accepted_at,
            Instant ready_at,
            Instant assigned_at,
            Instant picked_up_at,
            Instant delivered_at,
            Instant cancelled_at,
            Instant updated_at
    ) {
    }

    @RegisterForReflection
    public record OrderTrackingEvent(
            String event,
            UUID order_id,
            OrderStatus status,
            PaymentStatus payment_status,
            UUID rider_id,
            Double rider_lat,
            Double rider_lng,
            Boolean rider_online,
            Long eta_seconds,
            Instant eta_at,
            Instant timestamp
    ) {
    }
}
