package com.tomato.utils;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class PayloadHasherTest {

    @Test
    void sha256HandlesNullEmptyDeterminismAndMutations() {
        String nullHash = PayloadHasher.sha256Hex(null);
        String emptyHash = PayloadHasher.sha256Hex("");
        assertEquals(64, nullHash.length());
        assertEquals(emptyHash, nullHash);

        String h1 = PayloadHasher.sha256Hex("{\"a\":1}");
        String h2 = PayloadHasher.sha256Hex("{\"a\":1}");
        String h3 = PayloadHasher.sha256Hex("{\"a\":2}");
        assertEquals(h1, h2);
        assertNotEquals(h1, h3);
    }
}
