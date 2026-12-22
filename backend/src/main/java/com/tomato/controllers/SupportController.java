package com.tomato.controllers;

import com.tomato.dtos.ApiErrorResponse;
import com.tomato.dtos.SupportDtos.DelayClassificationResponse;
import com.tomato.dtos.SupportDtos.SupportAskRequest;
import com.tomato.dtos.SupportDtos.SupportAskResponse;
import com.tomato.service.SupportService;
import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.validation.Valid;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.parameters.Parameter;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;
import org.eclipse.microprofile.openapi.annotations.security.SecurityRequirement;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

import java.util.List;

@Path("/api/support")
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "Support")
@SecurityRequirement(name = "bearerAuth")
public class SupportController {

    @Inject
    SupportService supportService;

    @POST
    @Path("/ask")
    @RunOnVirtualThread
    @Consumes(MediaType.APPLICATION_JSON)
    @RolesAllowed({"CUSTOMER", "RESTAURANT", "RIDER", "ADMIN"})
    @Operation(
            summary = "Ask AI order support",
            description = "Answers 'where is my order?' or 'why is it late?' strictly from real PostgreSQL/Redis state via LangChain4j Gemini @Tool calls. Protected by AiCallGuard (concurrency cap + circuit breaker + 10s timeout) with deterministic fallback (ai_fallback=true) when AI is unavailable."
    )
    @APIResponses({
            @APIResponse(responseCode = "200", description = "Grounded answer returned",
                    content = @Content(schema = @Schema(implementation = SupportAskResponse.class))),
            @APIResponse(responseCode = "400", description = "Validation error",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "401", description = "Missing or invalid Bearer JWT",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "403", description = "Actor does not have access to this order",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "404", description = "Order not found",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "429", description = "Support rate limit exceeded",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public SupportAskResponse ask(@Valid SupportAskRequest req) {
        return supportService.ask(req);
    }

    @GET
    @Path("/delays")
    @RolesAllowed({"ADMIN"})
    @Tag(name = "Ops")
    @Operation(
            summary = "List recent order delay classifications",
            description = "Returns deterministic delay reasons classified from order timestamps, offer retries, and rider freshness. ADMIN only."
    )
    @APIResponses({
            @APIResponse(responseCode = "200", description = "Recent delay classifications"),
            @APIResponse(responseCode = "401", description = "Missing or invalid Bearer JWT",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "403", description = "ADMIN role required",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public List<DelayClassificationResponse> listDelays(
            @Parameter(description = "Max records to return (1-200)", example = "50")
            @QueryParam("limit") @DefaultValue("50") int limit
    ) {
        return supportService.listRecentDelays(limit);
    }
}
