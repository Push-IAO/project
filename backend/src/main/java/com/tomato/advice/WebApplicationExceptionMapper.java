package com.tomato.advice;

import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;
import tools.jackson.core.JacksonException;

@Provider
public class WebApplicationExceptionMapper implements ExceptionMapper<WebApplicationException> {

    @Override
    public Response toResponse(WebApplicationException e) {
        int status = e.getResponse() != null ? e.getResponse().getStatus() : 500;
        if (status == 400 && hasJacksonCause(e)) {
            return ErrorResponseBuilder.build(400, "INVALID_JSON", "Malformed JSON request payload");
        }
        String code = switch (status) {
            case 400 -> "BAD_REQUEST";
            case 401 -> "UNAUTHORIZED";
            case 403 -> "FORBIDDEN";
            case 404 -> "NOT_FOUND";
            case 405 -> "METHOD_NOT_ALLOWED";
            case 409 -> "CONFLICT";
            case 415 -> "UNSUPPORTED_MEDIA_TYPE";
            default -> "HTTP_ERROR";
        };
        String message = e.getMessage() != null && !e.getMessage().isBlank() ? e.getMessage() : code;
        return ErrorResponseBuilder.build(status, code, message);
    }

    private static boolean hasJacksonCause(Throwable t) {
        Throwable curr = t;
        while (curr != null) {
            if (curr instanceof JacksonException) {
                return true;
            }
            curr = curr.getCause();
        }
        return false;
    }
}
