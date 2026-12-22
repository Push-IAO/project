package com.tomato.utils;

import com.tomato.entities.OrderStatus;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ParseUtilsAndCoordsTest {

    @Test
    void parseUtilsHandlesValidNullAndMalformedValues() {
        assertEquals(42, ParseUtils.parseInt("42", 7));
        assertEquals(7, ParseUtils.parseInt(null, 7));
        assertEquals(7, ParseUtils.parseInt("bad", 7));

        assertEquals(123456789012L, ParseUtils.parseLong("123456789012", 9L));
        assertEquals(9L, ParseUtils.parseLong(null, 9L));
        assertEquals(9L, ParseUtils.parseLong("nan", 9L));

        assertEquals(12.9716, ParseUtils.parseDouble("12.9716", 1.5), 1e-6);
        assertEquals(1.5, ParseUtils.parseDouble(null, 1.5), 1e-6);
        assertEquals(1.5, ParseUtils.parseDouble("oops", 1.5), 1e-6);
    }

    @Test
    void activeOrderCoordsRoundTripsAndRejectsMalformedEntries() {
        String encoded = ActiveOrderCoords.encode(OrderStatus.PICKED_UP, 12.9716, 77.5946, 12.9816, 77.6046);
        Optional<ActiveOrderCoords> decoded = ActiveOrderCoords.decode(encoded);
        assertTrue(decoded.isPresent());
        ActiveOrderCoords c = decoded.get();
        assertEquals(OrderStatus.PICKED_UP, c.status());
        assertEquals(12.9716, c.pickupLat(), 1e-6);
        assertEquals(77.5946, c.pickupLng(), 1e-6);
        assertEquals(12.9816, c.dropoffLat(), 1e-6);
        assertEquals(77.6046, c.dropoffLng(), 1e-6);
        assertEquals(encoded, c.encode());
        assertEquals(12.9716, c.toRouteLeg().pickupLat(), 1e-6);

        assertTrue(ActiveOrderCoords.decode(null).isEmpty());
        assertTrue(ActiveOrderCoords.decode("READY|1|2").isEmpty());
        assertTrue(ActiveOrderCoords.decode("BOGUS|1|2|3|4").isEmpty());
        assertTrue(ActiveOrderCoords.decode("READY|a|2|3|4").isEmpty());
    }
}
