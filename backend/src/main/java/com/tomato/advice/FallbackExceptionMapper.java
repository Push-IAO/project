package com.tomato.advice;

import com.tomato.filter.RequestCorrelationFilter;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;
import org.jboss.logging.Logger;

import java.time.format.DateTimeParseException;

@Provider
public class FallbackExceptionMapper implements ExceptionMapper<Throwable> {

    private static final Logger LOG = Logger.getLogger(FallbackExceptionMapper.class);

    @Override
    public Response toResponse(Throwable e) {
        if (e instanceof IllegalArgumentException iae) {
            return ErrorResponseBuilder.build(400, "INVALID_ARGUMENT", iae.getMessage());
        }
        if (e instanceof DateTimeParseException) {
            return ErrorResponseBuilder.build(400, "INVALID_TIMESTAMP", "Invalid ISO-8601 timestamp format");
        }
        Response transientDb = PersistenceExceptionMapper.mapTransientDbError(e);
        if (transientDb != null) {
            return transientDb;
        }
        if (isRedisFailure(e)) {
            LOG.errorf(e, "Redis unavailable [request_id=%s]", RequestCorrelationFilter.currentRequestId());
            return ErrorResponseBuilder.build(503, "REDIS_UNAVAILABLE", "Realtime data store is temporarily unavailable");
        }
        String reqId = RequestCorrelationFilter.currentRequestId();
        LOG.errorf(e, "Unhandled exception [request_id=%s]", reqId);
        return ErrorResponseBuilder.build(500, "INTERNAL_ERROR", "An unexpected error occurred");
    }

    private static boolean isRedisFailure(Throwable e) {
        Throwable curr = e;
        while (curr != null) {
            String pkg = curr.getClass().getPackageName();
            if (pkg.startsWith("io.vertx.redis") || pkg.startsWith("io.quarkus.redis")) {
                return true;
            }
            curr = curr.getCause();
        }
        return false;
    }
}
