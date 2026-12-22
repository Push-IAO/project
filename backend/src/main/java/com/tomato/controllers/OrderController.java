package com.tomato.controllers;

import com.tomato.dtos.ApiErrorResponse;
import com.tomato.dtos.OrderDtos.CreateOrderRequest;
import com.tomato.dtos.OrderDtos.OrderResponse;
import com.tomato.dtos.OrderDtos.OrderTrackingEvent;
import com.tomato.dtos.OrderDtos.UpdateOrderStatusRequest;
import com.tomato.filter.CurrentActor;
import com.tomato.service.OrderService;
import com.tomato.service.OrderService.CreateOrderOutcome;
import com.tomato.service.TrackingHubService;
import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.validation.Valid;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.sse.Sse;
import jakarta.ws.rs.sse.SseEventSink;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.enums.ParameterIn;
import org.eclipse.microprofile.openapi.annotations.headers.Header;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.parameters.Parameter;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;
import org.eclipse.microprofile.openapi.annotations.security.SecurityRequirement;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

import java.util.UUID;

@Path("/api/orders")
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "Orders")
@SecurityRequirement(name = "bearerAuth")
public class OrderController {

    @Inject
    OrderService orderService;

    @Inject
    TrackingHubService trackingHub;

    @Inject
    CurrentActor currentActor;

    @POST
    @RunOnVirtualThread
    @Consumes(MediaType.APPLICATION_JSON)
    @RolesAllowed({"CUSTOMER", "ADMIN"})
    @Operation(
            summary = "Create an order idempotently",
            description = "Creates a new PLACED order with payment_status=PENDING. Repeating the same Idempotency-Key with identical payload replays the original order (HTTP 200 with Idempotency-Replayed: true); a different payload returns 409."
    )
    @APIResponses({
            @APIResponse(responseCode = "201", description = "Order created",
                    content = @Content(schema = @Schema(implementation = OrderResponse.class))),
            @APIResponse(responseCode = "200", description = "Idempotent replay of existing order",
                    headers = @Header(name = "Idempotency-Replayed", description = "Set to 'true' on replay",
                            schema = @Schema(implementation = String.class)),
                    content = @Content(schema = @Schema(implementation = OrderResponse.class))),
            @APIResponse(responseCode = "400", description = "Validation error or missing Idempotency-Key",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "401", description = "Missing or invalid Bearer JWT",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "403", description = "CUSTOMER or ADMIN role required",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "404", description = "Restaurant not found",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "409", description = "Idempotency key reused with a different payload or still in flight",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "429", description = "Order creation rate limit exceeded",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "503", description = "Database temporarily busy or unavailable",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public Response createOrder(
            @Parameter(in = ParameterIn.HEADER, name = "Idempotency-Key", required = true,
                    description = "Client-supplied key ensuring at-most-once order creation per actor")
            @HeaderParam("Idempotency-Key") String idempotencyKey,
            @Valid CreateOrderRequest req
    ) {
        CreateOrderOutcome outcome = orderService.createOrder(
                currentActor.actorId(),
                currentActor.role(),
                idempotencyKey,
                req
        );
        Response.ResponseBuilder builder = Response.status(outcome.replayed() ? Response.Status.OK : Response.Status.CREATED)
                .entity(outcome.order());
        if (outcome.replayed()) {
            builder.header("Idempotency-Replayed", "true");
        }
        return builder.build();
    }

    @GET
    @Path("/{id}")
    @RunOnVirtualThread
    @RolesAllowed({"CUSTOMER", "RESTAURANT", "RIDER", "ADMIN"})
    @Operation(
            summary = "Get order details and live ETA",
            description = "Returns full order JSON (including id, status, total), payment status, assigned rider live location from Redis, and recalculated ETA."
    )
    @APIResponses({
            @APIResponse(responseCode = "200", description = "Order returned",
                    content = @Content(schema = @Schema(implementation = OrderResponse.class))),
            @APIResponse(responseCode = "401", description = "Missing or invalid Bearer JWT",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "403", description = "Actor does not have access to this order",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "404", description = "Order not found",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public OrderResponse getOrder(
            @Parameter(description = "Order UUID") @PathParam("id") UUID id
    ) {
        return orderService.getOrder(id, currentActor.actorId(), currentActor.role());
    }

    @POST
    @Path("/{id}/status")
    @RunOnVirtualThread
    @Consumes(MediaType.APPLICATION_JSON)
    @RolesAllowed({"CUSTOMER", "RESTAURANT", "RIDER", "ADMIN"})
    @Operation(
            summary = "Transition order status",
            description = "Enforces strict lifecycle transitions (PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED, plus cancellation rules) and gates ACCEPTED on payment_status=SUCCEEDED. Transitioning to READY enqueues async dispatch via Redis Streams."
    )
    @APIResponses({
            @APIResponse(responseCode = "200", description = "Order status updated",
                    content = @Content(schema = @Schema(implementation = OrderResponse.class))),
            @APIResponse(responseCode = "400", description = "Validation error",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "401", description = "Missing or invalid Bearer JWT",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "403", description = "Role or ownership not allowed for this transition",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "404", description = "Order not found",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "409", description = "Illegal state transition, unpaid order, or concurrent modification",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "503", description = "Database temporarily busy or unavailable",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public OrderResponse updateStatus(
            @Parameter(description = "Order UUID") @PathParam("id") UUID id,
            @Valid UpdateOrderStatusRequest req
    ) {
        return orderService.updateStatus(id, currentActor.actorId(), currentActor.role(), req);
    }

    @GET
    @Path("/{id}/track")
    @Produces(MediaType.SERVER_SENT_EVENTS)
    @RolesAllowed({"CUSTOMER", "RESTAURANT", "RIDER", "ADMIN"})
    @Operation(
            summary = "Subscribe to live order tracking (SSE)",
            description = "Streams Server-Sent Events (text/event-stream) for an order: 'snapshot' on connect, 'status' on lifecycle/payment changes, 'location' on assigned rider pings with updated ETA, and ': keepalive' comments every 15s. Accepts Authorization: Bearer <jwt> or ?token=<jwt> for browser EventSource. Closes cleanly on DELIVERED or CANCELLED."
    )
    @APIResponses({
            @APIResponse(responseCode = "200", description = "SSE stream opened",
                    content = @Content(mediaType = MediaType.SERVER_SENT_EVENTS,
                            schema = @Schema(implementation = OrderTrackingEvent.class))),
            @APIResponse(responseCode = "401", description = "Missing or invalid JWT",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "403", description = "Actor does not have access to this order",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @APIResponse(responseCode = "404", description = "Order not found",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public void trackOrder(
            @Parameter(description = "Order UUID") @PathParam("id") UUID id,
            @Context SseEventSink sink,
            @Context Sse sse
    ) {
        OrderTrackingEvent snapshot = orderService.buildSnapshot(id, currentActor.actorId(), currentActor.role());
        trackingHub.register(id, sink, sse, snapshot);
    }
}
