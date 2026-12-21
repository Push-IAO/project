package com.tomato.controllers;

import com.tomato.dtos.OpsDtos.SurgeSnapshotResponse;
import com.tomato.service.SurgeService;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.security.SecurityRequirement;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

@Path("/api/ops")
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "Support")
@SecurityRequirement(name = "bearerAuth")
public class OpsController {

    @Inject
    SurgeService surgeService;

    @GET
    @Path("/surge")
    @RolesAllowed({"ADMIN"})
    @Operation(summary = "Inspect live zone demand, available riders, and surge multiplier for a coordinate cell")
    public SurgeSnapshotResponse getSurge(
            @QueryParam("lat") @DecimalMin("-90.0") @DecimalMax("90.0") double lat,
            @QueryParam("lng") @DecimalMin("-180.0") @DecimalMax("180.0") double lng
    ) {
        return surgeService.snapshot(lat, lng);
    }
}
