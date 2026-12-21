package com.tomato.controllers;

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
    @Operation(summary = "Provision eval riders, restaurants, and customers (enabled via EVAL_MODE_ENABLED=true)")
    public EvalActorsResponse createActors(@Valid EvalActorsRequest req) {
        return evalActorService.provision(req);
    }
}
