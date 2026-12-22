package com.tomato.controllers;

import com.tomato.dtos.ApiErrorResponse;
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
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;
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
    @Operation(
            summary = "Register a new account",
            description = "Creates a CUSTOMER, RESTAURANT, or RIDER actor and returns a signed HS256 JWT. ADMIN registration is not permitted publicly."
    )
    @APIResponses({
            @APIResponse(responseCode = "201", description = "Account created",
                    content = @Content(schema = @Schema(implementation = AuthResponse.class))),
            @APIResponse(responseCode = "400", description = "Validation error or invalid role",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "409", description = "Email already registered",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "429", description = "Auth rate limit exceeded",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public Response register(@Valid RegisterRequest req) {
        AuthResponse resp = authService.register(req);
        return Response.status(Response.Status.CREATED).entity(resp).build();
    }

    @POST
    @Path("/login")
    @PermitAll
    @Operation(
            summary = "Authenticate with email and password",
            description = "Verifies BCrypt credentials and returns a signed HS256 Bearer JWT."
    )
    @APIResponses({
            @APIResponse(responseCode = "200", description = "Authenticated",
                    content = @Content(schema = @Schema(implementation = AuthResponse.class))),
            @APIResponse(responseCode = "400", description = "Validation error",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "401", description = "Invalid email or password",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "429", description = "Auth rate limit exceeded",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public AuthResponse login(@Valid LoginRequest req) {
        return authService.login(req);
    }
}
