package com.tomato.controllers;

import com.tomato.dtos.AuthDtos.AuthResponse;
import com.tomato.dtos.AuthDtos.LoginRequest;
import com.tomato.dtos.AuthDtos.RegisterRequest;
import com.tomato.service.AuthService;
import jakarta.annotation.security.PermitAll;
import jakarta.inject.Inject;
import jakarta.validation.Valid;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

@Path("/api/auth")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "Auth")
public class AuthController {

    @Inject
    AuthService authService;

    @POST
    @Path("/register")
    @PermitAll
    @Operation(summary = "Register a customer, restaurant, or rider and receive an HS256 JWT")
    public Response register(@Valid RegisterRequest req) {
        AuthResponse resp = authService.register(req);
        return Response.status(Response.Status.CREATED).entity(resp).build();
    }

    @POST
    @Path("/login")
    @PermitAll
    @Operation(summary = "Authenticate with email and password to receive an HS256 JWT")
    public AuthResponse login(@Valid LoginRequest req) {
        return authService.login(req);
    }
}
