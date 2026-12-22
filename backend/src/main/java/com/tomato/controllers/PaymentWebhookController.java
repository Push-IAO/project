package com.tomato.controllers;

import com.tomato.dtos.ApiErrorResponse;
import com.tomato.dtos.PaymentDtos.PaymentWebhookAck;
import com.tomato.dtos.PaymentDtos.PaymentWebhookEvent;
import com.tomato.service.PaymentWebhookService;
import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.annotation.security.PermitAll;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.enums.ParameterIn;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.parameters.Parameter;
import org.eclipse.microprofile.openapi.annotations.parameters.RequestBody;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

@Path("/api/payments")
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "Payments")
public class PaymentWebhookController {

    @Inject
    PaymentWebhookService paymentWebhookService;

    // Reads raw bytes directly so HMAC-SHA256 verification matches the exact signed payload.
    @POST
    @Path("/webhook")
    @RunOnVirtualThread
    @PermitAll
    @Consumes(MediaType.APPLICATION_JSON)
    @Operation(
            summary = "Process signed payment webhook",
            description = "Verifies HMAC-SHA256 header X-Signature: t=<unix_seconds>,v1=<hex HMAC-SHA256(secret, '<t>.<raw body>')>, enforces timestamp skew window, and records the event idempotently in a single transaction."
    )
    @RequestBody(
            required = true,
            description = "Payment provider webhook event payload (raw bytes are verified against X-Signature)",
            content = @Content(
                    mediaType = MediaType.APPLICATION_JSON,
                    schema = @Schema(implementation = PaymentWebhookEvent.class)
            )
    )
    @APIResponses({
            @APIResponse(responseCode = "200", description = "Event handled (status: PROCESSED, DUPLICATE, or IGNORED)",
                    content = @Content(schema = @Schema(implementation = PaymentWebhookAck.class))),
            @APIResponse(responseCode = "400", description = "Malformed payload or missing required payment fields",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "401", description = "Missing, stale, or invalid HMAC signature",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "404", description = "Referenced order not found (audit row recorded)",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "409", description = "Payment amount does not match order total (audit row recorded)",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "503", description = "Database temporarily busy or unavailable",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public PaymentWebhookAck webhook(
            @Parameter(in = ParameterIn.HEADER, name = "X-Signature", required = true,
                    description = "Format: t=<unix_seconds>,v1=<hex HMAC-SHA256(secret, '<t>.<raw body>')>")
            @HeaderParam("X-Signature") String signatureHeader,
            byte[] rawBody
    ) {
        return paymentWebhookService.handleWebhook(signatureHeader, rawBody);
    }
}
