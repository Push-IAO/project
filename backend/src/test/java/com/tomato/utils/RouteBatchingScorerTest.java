package com.tomato.utils;

import com.tomato.utils.RouteBatchingScorer.RouteLeg;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RouteBatchingScorerTest {

    @Test
    void acceptsSameRestaurantAlignedDirectionBatch() {
        RouteLeg active = new RouteLeg(12.9716, 77.5946, 12.9900, 77.6100);
        RouteLeg candidate = new RouteLeg(12.9716, 77.5946, 12.9950, 77.6140);

        var eval = RouteBatchingScorer.evaluate(
                12.9710, 77.5940, active, candidate,
                1.5, 3.0, 0.35, 8.0, 25.0, 1.35
        );
        assertTrue(eval.compatible());
        assertTrue(eval.detourKm() < 1.5);
        assertTrue(eval.detourMinutes() < 5.0);
    }

    @Test
    void choosesShorterStopSequenceWhenCandidateDropoffIsCloser() {
        RouteLeg active = new RouteLeg(12.9700, 77.5900, 13.0200, 77.6400);
        RouteLeg candidate = new RouteLeg(12.9710, 77.5910, 12.9850, 77.6050);

        var eval = RouteBatchingScorer.evaluate(
                12.9690, 77.5890, active, candidate,
                1.5, 10.0, 0.35, 15.0, 25.0, 1.35
        );
        assertTrue(eval.compatible());
        assertEquals("P1->P2->D2->D1", eval.stopSequence());
    }

    @Test
    void rejectsExcessivePickupDetourAndOppositeDirection() {
        RouteLeg active = new RouteLeg(12.9716, 77.5946, 13.0200, 77.6300);

        // Pickup 5 km away
        RouteLeg farPickup = new RouteLeg(13.0150, 77.5946, 13.0250, 77.6350);
        assertFalse(RouteBatchingScorer.evaluate(
                12.9716, 77.5946, active, farPickup,
                1.5, 3.0, 0.35, 8.0, 25.0, 1.35
        ).compatible());

        // Same restaurant but opposite direction (far south vs north)
        RouteLeg opposite = new RouteLeg(12.9716, 77.5946, 12.9200, 77.5500);
        assertFalse(RouteBatchingScorer.evaluate(
                12.9716, 77.5946, active, opposite,
                1.5, 3.0, 0.35, 8.0, 25.0, 1.35
        ).compatible());
    }
}
