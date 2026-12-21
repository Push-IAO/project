package com.tomato.advice;

import com.tomato.filter.RequestCorrelationFilter;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;
import org.jboss.logging.Logger;

@Provider
public class FallbackExceptionMapper implements ExceptionMapper<Throwable> {

    private static final Logger LOG = Logger.getLogger(FallbackExceptionMapper.class);

    @Override
    public Response toResponse(Throwable e) {
        if (e instanceof IllegalArgumentException iae) {
            return ErrorResponseBuilder.build(400, "INVALID_ARGUMENT", iae.getMessage());
        }
        String reqId = RequestCorrelationFilter.currentRequestId();
        LOG.errorf(e, "Unhandled exception [request_id=%s]", reqId);
        return ErrorResponseBuilder.build(500, "INTERNAL_ERROR", "An unexpected error occurred");
    }
}
