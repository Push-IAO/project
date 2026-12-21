package com.tomato.advice;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;
import tools.jackson.core.JacksonException;

@Provider
public class JacksonExceptionMapper implements ExceptionMapper<JacksonException> {

    @Override
    public Response toResponse(JacksonException e) {
        return ErrorResponseBuilder.build(400, "INVALID_JSON", "Malformed JSON request payload");
    }
}
