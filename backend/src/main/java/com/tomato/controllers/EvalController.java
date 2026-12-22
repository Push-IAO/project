package com.tomato.controllers;

import com.tomato.dtos.ApiErrorResponse;
import com.tomato.dtos.EvalDtos.EvalActorsRequest;
import com.tomato.dtos.EvalDtos.EvalActorsResponse;
import com.tomato.service.EvalActorService;
import jakarta.annotation.security.PermitAll;
import jakarta.inject.Inject;
import jakarta.validation.Valid;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

@Path("/api/eval")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "Eval")
public class EvalController {

    @Inject
    EvalActorService evalActorService;

    @POST
    @Path("/actors")
    @PermitAll
    @Operation(
            summary = "Provision evaluation actors",
            description = "Creates riders, restaurants, and customers near the supplied coordinates and returns their IDs, JWTs, and capacities. Only available when EVAL_MODE_ENABLED=true."
    )
    @APIResponses({
            @APIResponse(responseCode = "200", description = "Actors provisioned",
                    content = @Content(schema = @Schema(implementation = EvalActorsResponse.class))),
            @APIResponse(responseCode = "400", description = "Invalid actor counts or coordinates",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "403", description = "Eval hook disabled (EVAL_MODE_ENABLED=false)",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public EvalActorsResponse createActors(@Valid EvalActorsRequest req) {
        return evalActorService.provision(req);
    }
}
