package com.tomato.filter;

import jakarta.annotation.Priority;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.ext.Provider;
import org.jboss.logging.Logger;

import java.util.UUID;

@Provider
@Priority(Priorities.HEADER_DECORATOR)
public class RequestCorrelationFilter implements ContainerRequestFilter, ContainerResponseFilter {

    public static final String REQUEST_ID_HEADER = "X-Request-Id";
    private static final String START_TIME_PROP = "tomato.startTimeNs";
    private static final ThreadLocal<String> CURRENT_REQUEST_ID = new ThreadLocal<>();
    private static final Logger LOG = Logger.getLogger(RequestCorrelationFilter.class);

    public static String currentRequestId() {
        String id = CURRENT_REQUEST_ID.get();
        return id != null ? id : "unknown";
    }

    @Override
    public void filter(ContainerRequestContext requestContext) {
        String reqId = requestContext.getHeaderString(REQUEST_ID_HEADER);
        if (reqId == null || reqId.isBlank()) {
            reqId = UUID.randomUUID().toString();
        }
        CURRENT_REQUEST_ID.set(reqId);
        requestContext.setProperty(REQUEST_ID_HEADER, reqId);
        requestContext.setProperty(START_TIME_PROP, System.nanoTime());
    }

    @Override
    public void filter(ContainerRequestContext requestContext, ContainerResponseContext responseContext) {
        try {
            Object reqId = requestContext.getProperty(REQUEST_ID_HEADER);
            if (reqId != null) {
                responseContext.getHeaders().putSingle(REQUEST_ID_HEADER, reqId.toString());
            }
            Object start = requestContext.getProperty(START_TIME_PROP);
            if (start instanceof Long startNs) {
                long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
                if (elapsedMs > 500) {
                    LOG.warnf("Slow request %s %s -> %d (%d ms) [request_id=%s]",
                            requestContext.getMethod(),
                            requestContext.getUriInfo().getPath(),
                            responseContext.getStatus(),
                            elapsedMs,
                            reqId);
                }
            }
        } finally {
            CURRENT_REQUEST_ID.remove();
        }
    }
}
