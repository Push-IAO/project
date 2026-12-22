package com.tomato.controllers;

import com.tomato.dtos.ApiErrorResponse;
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
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.parameters.Parameter;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;
import org.eclipse.microprofile.openapi.annotations.security.SecurityRequirement;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

@Path("/api/ops")
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "Ops")
@SecurityRequirement(name = "bearerAuth")
public class OpsController {

    @Inject
    SurgeService surgeService;

    @GET
    @Path("/surge")
    @RolesAllowed({"ADMIN"})
    @Operation(
            summary = "Get live surge pricing snapshot",
            description = "Returns live READY order demand, nearby online rider count, and calculated surge multiplier (1.00x-2.00x) for the ~2.5 km geo cell containing (lat, lng). ADMIN only."
    )
    @APIResponses({
            @APIResponse(responseCode = "200", description = "Surge snapshot returned",
                    content = @Content(schema = @Schema(implementation = SurgeSnapshotResponse.class))),
            @APIResponse(responseCode = "400", description = "Invalid coordinates",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "401", description = "Missing or invalid Bearer JWT",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "403", description = "ADMIN role required",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public SurgeSnapshotResponse getSurge(
            @Parameter(description = "Latitude (-90 to 90)", required = true, example = "12.9716")
            @QueryParam("lat") @DecimalMin("-90.0") @DecimalMax("90.0") double lat,
            @Parameter(description = "Longitude (-180 to 180)", required = true, example = "77.5946")
            @QueryParam("lng") @DecimalMin("-180.0") @DecimalMax("180.0") double lng
    ) {
        return surgeService.snapshot(lat, lng);
    }
}
