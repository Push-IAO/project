package com.tomato.utils;

import com.tomato.entities.OrderStatus;
import com.tomato.entities.Role;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderAccessPolicyAndEtaTest {

    @Test
    void orderAccessPolicyEnforcesViewAndTransitionRules() {
        UUID cust = UUID.randomUUID();
        UUID rest = UUID.randomUUID();
        UUID rider = UUID.randomUUID();
        UUID other = UUID.randomUUID();

        assertTrue(OrderAccessPolicy.canView(Role.ADMIN, other, cust, rest, rider));
        assertTrue(OrderAccessPolicy.canView(Role.CUSTOMER, cust, cust, rest, rider));
        assertFalse(OrderAccessPolicy.canView(Role.CUSTOMER, other, cust, rest, rider));
        assertTrue(OrderAccessPolicy.canView(Role.RESTAURANT, rest, cust, rest, rider));
        assertTrue(OrderAccessPolicy.canView(Role.RIDER, rider, cust, rest, rider));
        assertFalse(OrderAccessPolicy.canView(Role.RIDER, other, cust, rest, null));
        assertFalse(OrderAccessPolicy.canView(null, cust, cust, rest, rider));

        assertTrue(OrderAccessPolicy.canTransition(Role.CUSTOMER, cust, cust, rest, rider, OrderStatus.CANCELLED));
        assertFalse(OrderAccessPolicy.canTransition(Role.CUSTOMER, cust, cust, rest, rider, OrderStatus.ACCEPTED));
        assertTrue(OrderAccessPolicy.canTransition(Role.RESTAURANT, rest, cust, rest, rider, OrderStatus.READY));
        assertTrue(OrderAccessPolicy.canTransition(Role.RIDER, rider, cust, rest, rider, OrderStatus.PICKED_UP));
        assertTrue(OrderAccessPolicy.canTransition(Role.ADMIN, other, cust, rest, rider, OrderStatus.DELIVERED));
    }

    @Test
    void etaForOrderHandlesReadyPickedUpAndNonActiveStates() {
        Instant now = Instant.now();
        EtaCalculator.EtaEstimate readyEta = EtaCalculator.forOrder(
                OrderStatus.READY, 12.9716, 77.5946, 12.9756, 77.5986, 12.9856, 77.6086, 25.0, 1.35, now);
        EtaCalculator.EtaEstimate pickedEta = EtaCalculator.forOrder(
                OrderStatus.PICKED_UP, 12.9716, 77.5946, 12.9756, 77.5986, 12.9856, 77.6086, 25.0, 1.35, now);

        assertNotNull(readyEta);
        assertNotNull(pickedEta);
        assertTrue(readyEta.etaSeconds() >= pickedEta.etaSeconds());
        assertNull(EtaCalculator.forOrder(OrderStatus.PLACED, 12.97, 77.59, 12.97, 77.59, 12.98, 77.60, 25.0, 1.35, now));
        assertNull(EtaCalculator.forOrder(OrderStatus.DELIVERED, 12.97, 77.59, 12.97, 77.59, 12.98, 77.60, 25.0, 1.35, now));
    }
}
