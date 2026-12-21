package com.tomato.utils;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UuidV7Test {

    @Test
    void generatesUniqueTimeOrderedVersion7Uuids() {
        Set<UUID> seen = new HashSet<>();
        UUID prev = null;
        for (int i = 0; i < 5_000; i++) {
            UUID id = UuidV7.next();
            assertEquals(7, id.version());
            assertEquals(2, id.variant());
            assertTrue(seen.add(id));
            if (prev != null) {
                int msbCmp = Long.compareUnsigned(id.getMostSignificantBits(), prev.getMostSignificantBits());
                assertTrue(msbCmp > 0, "Expected monotonic ordering: prev=" + prev + " id=" + id);
            }
            prev = id;
        }
    }
}
