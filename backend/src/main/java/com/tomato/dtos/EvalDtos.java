package com.tomato.dtos;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import java.util.List;
import java.util.UUID;

public final class EvalDtos {

    private EvalDtos() {
    }

    public record GeoPoint(
            @NotNull @DecimalMin("-90.0") @DecimalMax("90.0") Double lat,
            @NotNull @DecimalMin("-180.0") @DecimalMax("180.0") Double lng
    ) {
    }

    public record EvalActorsRequest(
            @Min(0) @Max(200) int riders,
            @Min(0) @Max(100) int restaurants,
            @Min(0) @Max(200) int customers,
            @NotNull @Valid GeoPoint near,
            @Min(1) @Max(20) Integer rider_capacity
    ) {
    }

    public record EvalRiderDto(UUID id, String token, int capacity) {
    }

    public record EvalActorDto(UUID id, String token) {
    }

    public record EvalActorsResponse(
            List<EvalRiderDto> riders,
            List<EvalActorDto> restaurants,
            List<EvalActorDto> customers
    ) {
    }
}
