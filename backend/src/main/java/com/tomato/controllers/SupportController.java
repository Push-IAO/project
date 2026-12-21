package com.tomato.controllers;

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
    @Operation(summary = "Ask 'where is my order?' or 'why is it late?' answered via live tool calls")
    public SupportAskResponse ask(@Valid SupportAskRequest req) {
        return supportService.ask(req);
    }

    @GET
    @Path("/delays")
    @RolesAllowed({"ADMIN"})
    @Operation(summary = "List recent classified order delay reasons for ops")
    public List<DelayClassificationResponse> listDelays(@QueryParam("limit") @DefaultValue("50") int limit) {
        return supportService.listRecentDelays(limit);
    }
}
