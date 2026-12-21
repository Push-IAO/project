package com.tomato.config;

import org.eclipse.microprofile.openapi.annotations.OpenAPIDefinition;
import org.eclipse.microprofile.openapi.annotations.enums.SecuritySchemeType;
import org.eclipse.microprofile.openapi.annotations.info.Info;
import org.eclipse.microprofile.openapi.annotations.security.SecurityScheme;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

@OpenAPIDefinition(
        info = @Info(
                title = "Tomato Dispatch API",
                version = "1.0.0",
                description = "Real-time food delivery order lifecycle, async Redis Stream dispatch, rider location ingestion, SSE tracking, signed payment webhooks, and AI support."
        ),
        tags = {
                @Tag(name = "Auth", description = "Registration and HS256 JWT login"),
                @Tag(name = "Orders", description = "Idempotent order creation, state transitions, and live SSE tracking"),
                @Tag(name = "Riders", description = "High-frequency location pings and dispatch offer actions"),
                @Tag(name = "Payments", description = "Signed webhook event processing"),
                @Tag(name = "Support", description = "Tool-grounded AI support and ops delay classification"),
                @Tag(name = "Eval", description = "Evaluation actor provisioning hook (flag-gated)")
        }
)
@SecurityScheme(
        securitySchemeName = "bearerAuth",
        type = SecuritySchemeType.HTTP,
        scheme = "bearer",
        bearerFormat = "JWT"
)
public class OpenApiConfig {
}
