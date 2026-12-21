package com.tomato.controllers;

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
    @Operation(summary = "Ingest high-frequency rider GPS location ping into Redis GEO")
    public RiderLocationResponse updateLocation(
            @PathParam("id") UUID id,
            @Valid RiderLocationRequest req
    ) {
        currentActor.requireSelfOrAdmin(id);
        return locationService.ingestPing(id, req);
    }

    @GET
    @Path("/{id}/offers")
    @RunOnVirtualThread
    @RolesAllowed({"RIDER", "ADMIN"})
    @Operation(summary = "List active unexpired dispatch offers for a rider")
    public RiderOffersResponse listOffers(@PathParam("id") UUID id) {
        currentActor.requireSelfOrAdmin(id);
        return offerService.getActiveOffers(id);
    }

    @POST
    @Path("/{id}/offers/{offerId}/accept")
    @RunOnVirtualThread
    @RolesAllowed({"RIDER", "ADMIN"})
    @Operation(summary = "Atomically accept a dispatch offer within capacity and 30s TTL")
    public AcceptOfferResponse acceptOffer(
            @PathParam("id") UUID id,
            @PathParam("offerId") UUID offerId
    ) {
        currentActor.requireSelfOrAdmin(id);
        return offerService.acceptOffer(id, offerId);
    }

    @POST
    @Path("/{id}/offers/{offerId}/decline")
    @RunOnVirtualThread
    @RolesAllowed({"RIDER", "ADMIN"})
    @Operation(summary = "Decline an active dispatch offer and re-enqueue the order")
    public DeclineOfferResponse declineOffer(
            @PathParam("id") UUID id,
            @PathParam("offerId") UUID offerId
    ) {
        currentActor.requireSelfOrAdmin(id);
        return offerService.declineOffer(id, offerId);
    }
}
