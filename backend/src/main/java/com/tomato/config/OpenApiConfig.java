package com.tomato.config;

import jakarta.ws.rs.core.Application;
import org.eclipse.microprofile.openapi.annotations.OpenAPIDefinition;
import org.eclipse.microprofile.openapi.annotations.enums.SecuritySchemeType;
import org.eclipse.microprofile.openapi.annotations.info.Contact;
import org.eclipse.microprofile.openapi.annotations.info.Info;
import org.eclipse.microprofile.openapi.annotations.info.License;
import org.eclipse.microprofile.openapi.annotations.security.SecurityScheme;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

@OpenAPIDefinition(
        info = @Info(
                title = "Tomato Dispatch API",
                version = "1.0.0",
                description = "Real-time food delivery order lifecycle, async Redis Stream dispatch, rider location ingestion, SSE tracking, signed payment webhooks, route batching, surge pricing, rate limiting, and tool-grounded AI support.",
                contact = @Contact(name = "Pushpak Jaiswal", email = "pushpakmjaiswal@gmail.com"),
                license = @License(name = "MIT", url = "https://opensource.org/licenses/MIT")
        ),
        tags = {
                @Tag(name = "Auth", description = "Registration and HS256 JWT login"),
                @Tag(name = "Orders", description = "Idempotent order creation, state transitions, and live SSE tracking"),
                @Tag(name = "Riders", description = "High-frequency location pings and dispatch offer actions"),
                @Tag(name = "Payments", description = "HMAC-signed webhook event processing"),
                @Tag(name = "Support", description = "Tool-grounded AI support and delay reason classification"),
                @Tag(name = "Ops", description = "Admin operational visibility (surge snapshots and delay metrics)"),
                @Tag(name = "Eval", description = "Evaluation actor provisioning hook (enabled via EVAL_MODE_ENABLED=true)")
        }
)
@SecurityScheme(
        securitySchemeName = "bearerAuth",
        type = SecuritySchemeType.HTTP,
        scheme = "bearer",
        bearerFormat = "JWT"
)
public class OpenApiConfig extends Application {
}
