package com.tomato.controllers;

import com.tomato.dtos.ApiErrorResponse;
import com.tomato.dtos.RiderDtos.AcceptOfferResponse;
import com.tomato.dtos.RiderDtos.DeclineOfferResponse;
import com.tomato.dtos.RiderDtos.RiderLocationRequest;
import com.tomato.dtos.RiderDtos.RiderLocationResponse;
import com.tomato.dtos.RiderDtos.RiderOffersResponse;
import com.tomato.filter.CurrentActor;
import com.tomato.service.OfferService;
import com.tomato.service.RiderLocationService;
import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.validation.Valid;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.parameters.Parameter;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;
import org.eclipse.microprofile.openapi.annotations.security.SecurityRequirement;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

import java.util.UUID;

@Path("/api/riders")
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "Riders")
@SecurityRequirement(name = "bearerAuth")
public class RiderController {

    @Inject
    RiderLocationService locationService;

    @Inject
    OfferService offerService;

    @Inject
    CurrentActor currentActor;

    @POST
    @Path("/{id}/location")
    @RunOnVirtualThread
    @Consumes(MediaType.APPLICATION_JSON)
    @RolesAllowed({"RIDER", "ADMIN"})
    @Operation(
            summary = "Ingest rider GPS ping",
            description = "Updates rider coordinates and heartbeat in Redis GEO/HASH/ZSET via a single Lua call (flushed to Postgres in batches every 30s). Silent riders go offline after 60s."
    )
    @APIResponses({
            @APIResponse(responseCode = "200", description = "Ping recorded",
                    content = @Content(schema = @Schema(implementation = RiderLocationResponse.class))),
            @APIResponse(responseCode = "400", description = "Invalid coordinates or speed",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "401", description = "Missing or invalid Bearer JWT",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "403", description = "Must be the rider themselves or ADMIN",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "429", description = "Location ping rate limit exceeded",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public RiderLocationResponse updateLocation(
            @Parameter(description = "Rider UUID") @PathParam("id") UUID id,
            @Valid RiderLocationRequest req
    ) {
        currentActor.requireSelfOrAdmin(id);
        return locationService.ingestPing(id, req);
    }

    @GET
    @Path("/{id}/offers")
    @RunOnVirtualThread
    @RolesAllowed({"RIDER", "ADMIN"})
    @Operation(
            summary = "List active dispatch offers",
            description = "Returns unexpired PENDING offers for the rider (uses a zero-DB Redis fast path when the rider has no pending offers)."
    )
    @APIResponses({
            @APIResponse(responseCode = "200", description = "Active offers list",
                    content = @Content(schema = @Schema(implementation = RiderOffersResponse.class))),
            @APIResponse(responseCode = "401", description = "Missing or invalid Bearer JWT",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "403", description = "Must be the rider themselves or ADMIN",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public RiderOffersResponse listOffers(
            @Parameter(description = "Rider UUID") @PathParam("id") UUID id
    ) {
        currentActor.requireSelfOrAdmin(id);
        return offerService.getActiveOffers(id);
    }

    @POST
    @Path("/{id}/offers/{offerId}/accept")
    @RunOnVirtualThread
    @RolesAllowed({"RIDER", "ADMIN"})
    @Operation(
            summary = "Accept a dispatch offer atomically",
            description = "Claims the order using orders-first locking, partial unique indexes, and capacity checks within the 30s offer TTL. Propagates batch_group_id for co-routed orders."
    )
    @APIResponses({
            @APIResponse(responseCode = "200", description = "Offer accepted and order assigned",
                    content = @Content(schema = @Schema(implementation = AcceptOfferResponse.class))),
            @APIResponse(responseCode = "401", description = "Missing or invalid Bearer JWT",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "403", description = "Must be the rider themselves or ADMIN",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "409", description = "Offer expired/unavailable, order already assigned, or rider at capacity",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "503", description = "Database temporarily busy or unavailable",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public AcceptOfferResponse acceptOffer(
            @Parameter(description = "Rider UUID") @PathParam("id") UUID id,
            @Parameter(description = "Offer UUID") @PathParam("offerId") UUID offerId
    ) {
        currentActor.requireSelfOrAdmin(id);
        return offerService.acceptOffer(id, offerId);
    }

    @POST
    @Path("/{id}/offers/{offerId}/decline")
    @RunOnVirtualThread
    @RolesAllowed({"RIDER", "ADMIN"})
    @Operation(
            summary = "Decline a dispatch offer",
            description = "Marks the offer DECLINED and immediately re-enqueues the order for the next nearest eligible rider."
    )
    @APIResponses({
            @APIResponse(responseCode = "200", description = "Offer declined",
                    content = @Content(schema = @Schema(implementation = DeclineOfferResponse.class))),
            @APIResponse(responseCode = "401", description = "Missing or invalid Bearer JWT",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "403", description = "Must be the rider themselves or ADMIN",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "409", description = "Offer is no longer pending",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public DeclineOfferResponse declineOffer(
            @Parameter(description = "Rider UUID") @PathParam("id") UUID id,
            @Parameter(description = "Offer UUID") @PathParam("offerId") UUID offerId
    ) {
        currentActor.requireSelfOrAdmin(id);
        return offerService.declineOffer(id, offerId);
    }
}
