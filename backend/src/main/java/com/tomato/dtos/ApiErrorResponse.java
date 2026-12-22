package com.tomato.dtos;

import io.quarkus.runtime.annotations.RegisterForReflection;

import java.time.Instant;
import java.util.List;

@RegisterForReflection
public record ApiErrorResponse(
        String code,
        String message,
        int status,
        String request_id,
        Instant timestamp,
        List<String> details
) {
    public static ApiErrorResponse of(String code, String message, int status, String requestId) {
        return new ApiErrorResponse(code, message, status, requestId, Instant.now(), null);
    }

    public static ApiErrorResponse of(String code, String message, int status, String requestId, List<String> details) {
        return new ApiErrorResponse(code, message, status, requestId, Instant.now(), details);
    }
}
