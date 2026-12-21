package com.tomato.filter;

import io.quarkus.vertx.http.runtime.filters.Filters;
import io.vertx.core.http.HttpHeaders;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;

/**
 * Registers a Vert.x HTTP filter before SmallRye JWT auth so browser EventSource clients
 * can authenticate on GET /api/orders/{id}/track using ?token=<jwt>.
 */
@ApplicationScoped
public class SseQueryTokenFilter {

    void register(@Observes Filters filters) {
        filters.register(rc -> {
            String path = rc.normalizedPath();
            if (path != null && path.endsWith("/track")) {
                String existing = rc.request().getHeader(HttpHeaders.AUTHORIZATION);
                if (existing == null || existing.isBlank()) {
                    String token = rc.request().getParam("token");
                    if (token != null && !token.isBlank()) {
                        rc.request().headers().set(HttpHeaders.AUTHORIZATION, "Bearer " + token.trim());
                    }
                }
            }
            rc.next();
        }, 10_000);
    }
}
