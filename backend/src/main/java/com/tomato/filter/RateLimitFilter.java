package com.tomato.filter;

import com.tomato.advice.ErrorResponseBuilder;
import com.tomato.config.RedisKeys;
import com.tomato.config.RedisScripts;
import com.tomato.config.TomatoConfig;
import com.tomato.service.RedisLuaExecutor;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.redis.client.Response;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.ext.Provider;
import org.jboss.logging.Logger;

import java.util.List;

/**
 * Atomic 1-RTT Redis fixed-window rate limiter with per-route buckets.
 * Fails open on transient Redis errors and exempts health, docs, webhook, and eval routes.
 */
@Provider
@ApplicationScoped
@Priority(Priorities.AUTHORIZATION + 10)
public class RateLimitFilter implements ContainerRequestFilter, ContainerResponseFilter {

    private static final Logger LOG = Logger.getLogger(RateLimitFilter.class);
    private static final String HEADER_LIMIT = "X-RateLimit-Limit";
    private static final String HEADER_REMAINING = "X-RateLimit-Remaining";
    private static final String HEADER_RESET = "X-RateLimit-Reset";
    private static final String PROP_LIMIT = "tomato.rl.limit";
    private static final String PROP_REMAINING = "tomato.rl.remaining";
    private static final String PROP_RESET = "tomato.rl.reset";

    @Inject
    TomatoConfig config;

    @Inject
    RedisLuaExecutor lua;

    @Inject
    CurrentActor currentActor;

    @Context
    HttpServerRequest vertxRequest;

    @Override
    public void filter(ContainerRequestContext requestContext) {
        if (!config.rateLimit().enabled()) {
            return;
        }
        String path = requestContext.getUriInfo().getPath();
        String method = requestContext.getMethod();
        if (isExempt(method, path)) {
            return;
        }

        String bucket = resolveBucket(method, path);
        int limit = resolveLimit(bucket);
        int windowSec = config.rateLimit().windowSeconds();
        String subject = resolveSubject(requestContext);

        try {
            Response resp = lua.eval(
                    RedisScripts.RATE_LIMIT_CHECK,
                    List.of(RedisKeys.rateLimit(bucket, subject)),
                    List.of(Integer.toString(windowSec))
            );
            if (resp == null || resp.size() < 2) {
                return;
            }
            long count = resp.get(0).toLong();
            long ttl = Math.max(1L, resp.get(1).toLong());
            long remaining = Math.max(0L, limit - count);

            requestContext.setProperty(PROP_LIMIT, limit);
            requestContext.setProperty(PROP_REMAINING, remaining);
            requestContext.setProperty(PROP_RESET, ttl);

            if (count > limit) {
                var response = ErrorResponseBuilder.build(429, "RATE_LIMITED",
                        "Too many requests for " + bucket + "; retry in " + ttl + "s");
                response.getHeaders().putSingle("Retry-After", Long.toString(ttl));
                response.getHeaders().putSingle(HEADER_LIMIT, Integer.toString(limit));
                response.getHeaders().putSingle(HEADER_REMAINING, "0");
                response.getHeaders().putSingle(HEADER_RESET, Long.toString(ttl));
                requestContext.abortWith(response);
            }
        } catch (RuntimeException e) {
            // Fail open so transient Redis hiccups do not take down API traffic.
            LOG.warnf("Rate limiter failed open for %s %s: %s", method, path, e.getMessage());
        }
    }

    @Override
    public void filter(ContainerRequestContext requestContext, ContainerResponseContext responseContext) {
        Object limit = requestContext.getProperty(PROP_LIMIT);
        if (limit != null) {
            responseContext.getHeaders().putSingle(HEADER_LIMIT, limit.toString());
            responseContext.getHeaders().putSingle(HEADER_REMAINING, requestContext.getProperty(PROP_REMAINING).toString());
            responseContext.getHeaders().putSingle(HEADER_RESET, requestContext.getProperty(PROP_RESET).toString());
        }
    }

    static boolean isExempt(String path) {
        return isExempt(null, path);
    }

    static boolean isExempt(String method, String path) {
        if (path == null) {
            return true;
        }
        String normalized = path.startsWith("/") ? path : "/" + path;
        if (normalized.startsWith("/q/health")
                || normalized.startsWith("/q/openapi")
                || normalized.startsWith("/docs")
                || normalized.startsWith("/api/payments/webhook")
                || normalized.startsWith("/api/eval/")) {
            return true;
        }
        // Exempt high-frequency zero-DB rider offer polling and atomic accept/decline actions.
        if (normalized.startsWith("/api/riders/")) {
            if (normalized.endsWith("/offers") && (method == null || "GET".equalsIgnoreCase(method))) {
                return true;
            }
            if ((normalized.endsWith("/accept") || normalized.endsWith("/decline")) && normalized.contains("/offers/")) {
                return true;
            }
        }
        return false;
    }

    static String resolveBucket(String method, String path) {
        String normalized = path.startsWith("/") ? path : "/" + path;
        if (normalized.startsWith("/api/auth/")) {
            return "auth";
        }
        if ("POST".equalsIgnoreCase(method) && "/api/orders".equals(normalized)) {
            return "orders";
        }
        if ("POST".equalsIgnoreCase(method) && normalized.startsWith("/api/riders/") && normalized.endsWith("/location")) {
            return "location";
        }
        if (normalized.startsWith("/api/support/ask")) {
            return "support";
        }
        return "default";
    }

    int resolveLimit(String bucket) {
        TomatoConfig.RateLimitConfig rl = config.rateLimit();
        return switch (bucket) {
            case "auth" -> rl.authLimit();
            case "orders" -> rl.ordersLimit();
            case "location" -> rl.locationLimit();
            case "support" -> rl.supportLimit();
            default -> rl.defaultLimit();
        };
    }

    private String resolveSubject(ContainerRequestContext requestContext) {
        try {
            if (currentActor != null && currentActor.isAuthenticated()) {
                return "u:" + currentActor.actorId();
            }
        } catch (RuntimeException ignored) {
        }
        String forwarded = requestContext.getHeaderString("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return "ip:" + forwarded.split(",")[0].trim();
        }
        if (vertxRequest != null && vertxRequest.remoteAddress() != null) {
            return "ip:" + vertxRequest.remoteAddress().host();
        }
        return "ip:unknown";
    }
}
