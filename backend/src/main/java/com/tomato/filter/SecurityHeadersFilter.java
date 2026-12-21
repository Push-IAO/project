package com.tomato.filter;

import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.ext.Provider;

@Provider
public class SecurityHeadersFilter implements ContainerResponseFilter {

    @Override
    public void filter(ContainerRequestContext requestContext, ContainerResponseContext responseContext) {
        responseContext.getHeaders().putSingle("X-Content-Type-Options", "nosniff");
        MediaType type = responseContext.getMediaType();
        if (type == null || !MediaType.SERVER_SENT_EVENTS_TYPE.isCompatible(type)) {
            responseContext.getHeaders().putSingle("Cache-Control", "no-store");
        } else {
            responseContext.getHeaders().putSingle("Cache-Control", "no-cache");
            responseContext.getHeaders().putSingle("X-Accel-Buffering", "no");
        }
    }
}
