package com.tomato.utils;

import com.tomato.entities.OrderStatus;
import com.tomato.entities.Role;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderStateMachineTest {

    @Test
    void allowsHappyPathTransitions() {
        assertTrue(OrderStateMachine.canTransition(OrderStatus.PLACED, OrderStatus.ACCEPTED));
        assertTrue(OrderStateMachine.canTransition(OrderStatus.ACCEPTED, OrderStatus.READY));
        assertTrue(OrderStateMachine.canTransition(OrderStatus.READY, OrderStatus.PICKED_UP));
        assertTrue(OrderStateMachine.canTransition(OrderStatus.PICKED_UP, OrderStatus.DELIVERED));
    }

    @Test
    void rejectsIllegalAndTerminalTransitions() {
        assertFalse(OrderStateMachine.canTransition(OrderStatus.PLACED, OrderStatus.READY));
        assertFalse(OrderStateMachine.canTransition(OrderStatus.PLACED, OrderStatus.PICKED_UP));
        assertFalse(OrderStateMachine.canTransition(OrderStatus.PLACED, OrderStatus.DELIVERED));
        assertFalse(OrderStateMachine.canTransition(OrderStatus.ACCEPTED, OrderStatus.DELIVERED));
        assertFalse(OrderStateMachine.canTransition(OrderStatus.PICKED_UP, OrderStatus.CANCELLED));
        assertFalse(OrderStateMachine.canTransition(OrderStatus.DELIVERED, OrderStatus.CANCELLED));
        assertFalse(OrderStateMachine.canTransition(OrderStatus.CANCELLED, OrderStatus.PLACED));
    }

    @Test
    void enforcesRoleMatrix() {
        assertTrue(OrderStateMachine.isRoleAllowed(OrderStatus.PLACED, OrderStatus.ACCEPTED, Role.RESTAURANT));
        assertFalse(OrderStateMachine.isRoleAllowed(OrderStatus.PLACED, OrderStatus.ACCEPTED, Role.CUSTOMER));
        assertFalse(OrderStateMachine.isRoleAllowed(OrderStatus.PLACED, OrderStatus.ACCEPTED, Role.RIDER));

        assertTrue(OrderStateMachine.isRoleAllowed(OrderStatus.ACCEPTED, OrderStatus.READY, Role.RESTAURANT));
        assertFalse(OrderStateMachine.isRoleAllowed(OrderStatus.ACCEPTED, OrderStatus.READY, Role.RIDER));

        assertTrue(OrderStateMachine.isRoleAllowed(OrderStatus.READY, OrderStatus.PICKED_UP, Role.RIDER));
        assertFalse(OrderStateMachine.isRoleAllowed(OrderStatus.READY, OrderStatus.PICKED_UP, Role.RESTAURANT));

        assertTrue(OrderStateMachine.isRoleAllowed(OrderStatus.PICKED_UP, OrderStatus.DELIVERED, Role.RIDER));
        assertTrue(OrderStateMachine.isRoleAllowed(OrderStatus.PLACED, OrderStatus.CANCELLED, Role.CUSTOMER));
        assertFalse(OrderStateMachine.isRoleAllowed(OrderStatus.READY, OrderStatus.CANCELLED, Role.CUSTOMER));
        assertTrue(OrderStateMachine.isRoleAllowed(OrderStatus.READY, OrderStatus.CANCELLED, Role.ADMIN));
    }

    @Test
    void requiresPaymentOnlyForPlacedToAccepted() {
        assertTrue(OrderStateMachine.requiresPaymentSuccess(OrderStatus.PLACED, OrderStatus.ACCEPTED));
        assertFalse(OrderStateMachine.requiresPaymentSuccess(OrderStatus.PLACED, OrderStatus.CANCELLED));
        assertFalse(OrderStateMachine.requiresPaymentSuccess(OrderStatus.ACCEPTED, OrderStatus.READY));
    }
}
