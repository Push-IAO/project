package com.tomato.filter;

import jakarta.annotation.Priority;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.PreMatching;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.ext.Provider;

/**
 * Allows browser EventSource clients (which cannot set custom headers) to authenticate
 * on GET /api/orders/{id}/track using ?token=<jwt>.
 */
@Provider
@PreMatching
@Priority(Priorities.AUTHENTICATION - 10)
public class SseQueryTokenFilter implements ContainerRequestFilter {

    @Override
    public void filter(ContainerRequestContext requestContext) {
        String path = requestContext.getUriInfo().getPath();
        if (path == null || !path.endsWith("/track")) {
            return;
        }
        String auth = requestContext.getHeaderString(HttpHeaders.AUTHORIZATION);
        if (auth != null && !auth.isBlank()) {
            return;
        }
        String token = requestContext.getUriInfo().getQueryParameters().getFirst("token");
        if (token != null && !token.isBlank()) {
            requestContext.getHeaders().putSingle(HttpHeaders.AUTHORIZATION, "Bearer " + token.trim());
        }
    }
}
