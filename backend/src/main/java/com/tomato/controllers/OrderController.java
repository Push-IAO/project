package com.tomato.controllers;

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
    @Operation(summary = "Create an order idempotently using the Idempotency-Key header")
    public Response createOrder(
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
    @Operation(summary = "Get order details, payment status, live rider location, and ETA")
    public OrderResponse getOrder(@PathParam("id") UUID id) {
        return orderService.getOrder(id, currentActor.actorId(), currentActor.role());
    }

    @POST
    @Path("/{id}/status")
    @RunOnVirtualThread
    @Consumes(MediaType.APPLICATION_JSON)
    @RolesAllowed({"CUSTOMER", "RESTAURANT", "RIDER", "ADMIN"})
    @Operation(summary = "Transition order status through the strict lifecycle state machine")
    public OrderResponse updateStatus(
            @PathParam("id") UUID id,
            @Valid UpdateOrderStatusRequest req
    ) {
        return orderService.updateStatus(id, currentActor.actorId(), currentActor.role(), req);
    }

    @GET
    @Path("/{id}/track")
    @Produces(MediaType.SERVER_SENT_EVENTS)
    @RolesAllowed({"CUSTOMER", "RESTAURANT", "RIDER", "ADMIN"})
    @Operation(summary = "Subscribe to real-time order status, rider location, and ETA updates via SSE")
    public void trackOrder(
            @PathParam("id") UUID id,
            @Context SseEventSink sink,
            @Context Sse sse
    ) {
        OrderTrackingEvent snapshot = orderService.buildSnapshot(id, currentActor.actorId(), currentActor.role());
        trackingHub.register(id, sink, sse, snapshot);
    }
}
