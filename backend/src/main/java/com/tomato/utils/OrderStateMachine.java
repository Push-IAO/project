package com.tomato.utils;

import com.tomato.entities.OrderStatus;
import com.tomato.entities.Role;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * O(1) order lifecycle transition and role permission matrix backed by EnumMap/EnumSet bitmasks.
 */
public final class OrderStateMachine {

    private static final Map<OrderStatus, EnumSet<OrderStatus>> ALLOWED_TRANSITIONS = new EnumMap<>(OrderStatus.class);
    private static final Map<Transition, EnumSet<Role>> ALLOWED_ROLES = new EnumMap<>(Transition.class);

    public enum Transition {
        PLACED_TO_ACCEPTED,
        PLACED_TO_CANCELLED,
        ACCEPTED_TO_READY,
        ACCEPTED_TO_CANCELLED,
        READY_TO_PICKED_UP,
        READY_TO_CANCELLED,
        PICKED_UP_TO_DELIVERED;

        public static Transition of(OrderStatus from, OrderStatus to) {
            return switch (from) {
                case PLACED -> switch (to) {
                    case ACCEPTED -> PLACED_TO_ACCEPTED;
                    case CANCELLED -> PLACED_TO_CANCELLED;
                    default -> null;
                };
                case ACCEPTED -> switch (to) {
                    case READY -> ACCEPTED_TO_READY;
                    case CANCELLED -> ACCEPTED_TO_CANCELLED;
                    default -> null;
                };
                case READY -> switch (to) {
                    case PICKED_UP -> READY_TO_PICKED_UP;
                    case CANCELLED -> READY_TO_CANCELLED;
                    default -> null;
                };
                case PICKED_UP -> to == OrderStatus.DELIVERED ? PICKED_UP_TO_DELIVERED : null;
                case DELIVERED, CANCELLED -> null;
            };
        }
    }

    static {
        ALLOWED_TRANSITIONS.put(OrderStatus.PLACED, EnumSet.of(OrderStatus.ACCEPTED, OrderStatus.CANCELLED));
        ALLOWED_TRANSITIONS.put(OrderStatus.ACCEPTED, EnumSet.of(OrderStatus.READY, OrderStatus.CANCELLED));
        ALLOWED_TRANSITIONS.put(OrderStatus.READY, EnumSet.of(OrderStatus.PICKED_UP, OrderStatus.CANCELLED));
        ALLOWED_TRANSITIONS.put(OrderStatus.PICKED_UP, EnumSet.of(OrderStatus.DELIVERED));
        ALLOWED_TRANSITIONS.put(OrderStatus.DELIVERED, EnumSet.noneOf(OrderStatus.class));
        ALLOWED_TRANSITIONS.put(OrderStatus.CANCELLED, EnumSet.noneOf(OrderStatus.class));

        ALLOWED_ROLES.put(Transition.PLACED_TO_ACCEPTED, EnumSet.of(Role.RESTAURANT, Role.ADMIN));
        ALLOWED_ROLES.put(Transition.PLACED_TO_CANCELLED, EnumSet.of(Role.CUSTOMER, Role.RESTAURANT, Role.ADMIN));
        ALLOWED_ROLES.put(Transition.ACCEPTED_TO_READY, EnumSet.of(Role.RESTAURANT, Role.ADMIN));
        ALLOWED_ROLES.put(Transition.ACCEPTED_TO_CANCELLED, EnumSet.of(Role.CUSTOMER, Role.RESTAURANT, Role.ADMIN));
        ALLOWED_ROLES.put(Transition.READY_TO_PICKED_UP, EnumSet.of(Role.RIDER, Role.ADMIN));
        ALLOWED_ROLES.put(Transition.READY_TO_CANCELLED, EnumSet.of(Role.RESTAURANT, Role.ADMIN));
        ALLOWED_ROLES.put(Transition.PICKED_UP_TO_DELIVERED, EnumSet.of(Role.RIDER, Role.ADMIN));
    }

    private OrderStateMachine() {
    }

    public static boolean canTransition(OrderStatus from, OrderStatus to) {
        if (from == null || to == null) {
            return false;
        }
        return ALLOWED_TRANSITIONS.getOrDefault(from, EnumSet.noneOf(OrderStatus.class)).contains(to);
    }

    public static boolean isRoleAllowed(OrderStatus from, OrderStatus to, Role role) {
        Transition t = Transition.of(from, to);
        if (t == null || role == null) {
            return false;
        }
        return ALLOWED_ROLES.getOrDefault(t, EnumSet.noneOf(Role.class)).contains(role);
    }

    public static boolean requiresPaymentSuccess(OrderStatus from, OrderStatus to) {
        return from == OrderStatus.PLACED && to == OrderStatus.ACCEPTED;
    }

    public static Set<OrderStatus> allowedNext(OrderStatus from) {
        return ALLOWED_TRANSITIONS.getOrDefault(from, EnumSet.noneOf(OrderStatus.class));
    }
}
