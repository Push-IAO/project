package com.tomato.utils;

import com.tomato.entities.OrderStatus;
import com.tomato.entities.Role;

import java.util.UUID;

/**
 * Single source of truth for order read and status-transition ownership checks.
 */
public final class OrderAccessPolicy {

    private OrderAccessPolicy() {
    }

    public static boolean canView(Role role, UUID actorId, UUID customerId, UUID restaurantId, UUID riderId) {
        if (role == null || actorId == null) {
            return false;
        }
        return switch (role) {
            case ADMIN -> true;
            case CUSTOMER -> actorId.equals(customerId);
            case RESTAURANT -> actorId.equals(restaurantId);
            case RIDER -> actorId.equals(riderId);
        };
    }

    public static boolean canTransition(
            Role role, UUID actorId, UUID customerId, UUID restaurantId, UUID riderId, OrderStatus targetStatus
    ) {
        if (role == null || actorId == null) {
            return false;
        }
        return switch (role) {
            case ADMIN -> true;
            case CUSTOMER -> actorId.equals(customerId) && targetStatus == OrderStatus.CANCELLED;
            case RESTAURANT -> actorId.equals(restaurantId);
            case RIDER -> actorId.equals(riderId);
        };
    }
}
