package com.tomato.utils;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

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

    @Test
    void generatesUniqueUuidsAcrossConcurrentThreads() throws Exception {
        Set<UUID> all = ConcurrentHashMap.newKeySet();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < 8; t++) {
            futures.add(pool.submit(() -> {
                for (int i = 0; i < 1_000; i++) {
                    UUID id = UuidV7.next();
                    assertEquals(7, id.version());
                    assertTrue(all.add(id));
                }
            }));
        }
        for (Future<?> f : futures) {
            f.get(10, TimeUnit.SECONDS);
        }
        pool.shutdownNow();
        assertEquals(8_000, all.size());
    }
}
