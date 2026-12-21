package com.tomato.advice;

import com.tomato.dtos.ApiErrorResponse;
import com.tomato.filter.RequestCorrelationFilter;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

public final class ErrorResponseBuilder {

    private ErrorResponseBuilder() {
    }

    public static Response build(int status, String code, String message) {
        return build(status, code, message, null);
    }

    public static Response build(int status, String code, String message, java.util.List<String> details) {
        ApiErrorResponse body = ApiErrorResponse.of(code, message, status, RequestCorrelationFilter.currentRequestId(), details);
        return Response.status(status)
                .type(MediaType.APPLICATION_JSON_TYPE)
                .entity(body)
                .build();
    }
}
