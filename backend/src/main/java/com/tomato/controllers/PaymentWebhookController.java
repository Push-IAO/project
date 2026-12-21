package com.tomato.controllers;

import com.tomato.dtos.PaymentDtos.PaymentWebhookAck;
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
    @Operation(summary = "Verify HMAC X-Signature and idempotently process payment webhook events")
    public PaymentWebhookAck webhook(
            @HeaderParam("X-Signature") String signatureHeader,
            byte[] rawBody
    ) {
        return paymentWebhookService.handleWebhook(signatureHeader, rawBody);
    }
}
