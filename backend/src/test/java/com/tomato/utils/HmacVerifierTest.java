package com.tomato.utils;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HmacVerifierTest {

    private static final String SECRET = "whsec_aiopen_r2_test";

    @Test
    void verifiesValidSignatureIncludingReorderedHeaderAndEmptyBody() {
        long now = 1_700_000_000L;
        byte[] body = "{\"id\":\"evt_1\",\"type\":\"payment.succeeded\"}".getBytes(StandardCharsets.UTF_8);
        String header = HmacVerifier.sign(SECRET, now, body);

        var result = HmacVerifier.verify(header, body, SECRET, now + 10, 300);
        assertTrue(result.valid());
        assertEquals(now, result.timestamp());

        String[] parts = header.split(",");
        String reordered = " " + parts[1] + " , " + parts[0] + " ";
        assertTrue(HmacVerifier.verify(reordered, body, SECRET, now, 300).valid());

        String emptySig = HmacVerifier.sign(SECRET, now, new byte[0]);
        assertTrue(HmacVerifier.verify(emptySig, new byte[0], SECRET, now, 300).valid());
    }

    @Test
    void rejectsTamperedBodyAndWrongOrMissingSecret() {
        long now = 1_700_000_000L;
        byte[] body = "{\"amount\":10.00}".getBytes(StandardCharsets.UTF_8);
        byte[] tampered = "{\"amount\":99.00}".getBytes(StandardCharsets.UTF_8);
        String header = HmacVerifier.sign(SECRET, now, body);

        assertFalse(HmacVerifier.verify(header, tampered, SECRET, now, 300).valid());
        assertFalse(HmacVerifier.verify(header, body, "wrong_secret", now, 300).valid());
        assertFalse(HmacVerifier.verify(header, body, "", now, 300).valid());
        assertFalse(HmacVerifier.verify(header, body, null, now, 300).valid());
    }

    @Test
    void rejectsExpiredFutureOrMalformedHeaders() {
        long now = 1_700_000_000L;
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        assertFalse(HmacVerifier.verify(HmacVerifier.sign(SECRET, now - 301, body), body, SECRET, now, 300).valid());
        assertFalse(HmacVerifier.verify(HmacVerifier.sign(SECRET, now + 301, body), body, SECRET, now, 300).valid());
        assertFalse(HmacVerifier.verify(null, body, SECRET, now, 300).valid());
        assertFalse(HmacVerifier.verify("   ", body, SECRET, now, 300).valid());
        assertFalse(HmacVerifier.verify("t=abc,v1=" + "a".repeat(64), body, SECRET, now, 300).valid());
        assertFalse(HmacVerifier.verify("t=" + now + ",v1=1234", body, SECRET, now, 300).valid());
        assertFalse(HmacVerifier.verify("t=" + now + ",v1=" + "z".repeat(64), body, SECRET, now, 300).valid());
    }
}
