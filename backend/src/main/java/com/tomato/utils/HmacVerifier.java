package com.tomato.utils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * Verifies Stripe-style X-Signature headers: "t=<unix_seconds>,v1=<hex HMAC-SHA256(secret, t + '.' + rawBody)>".
 * Uses constant-time digest comparison to avoid timing side channels.
 */
public final class HmacVerifier {

    private static final HexFormat HEX = HexFormat.of();

    private HmacVerifier() {
    }

    public record VerificationResult(boolean valid, long timestamp, String error) {
    }

    public static VerificationResult verify(
            String signatureHeader,
            byte[] rawBody,
            String secret,
            long nowEpochSeconds,
            long maxSkewSeconds
    ) {
        if (signatureHeader == null || signatureHeader.isBlank()) {
            return new VerificationResult(false, 0, "Missing X-Signature header");
        }
        if (secret == null || secret.isEmpty()) {
            return new VerificationResult(false, 0, "Webhook secret is not configured");
        }

        long timestamp = -1L;
        String providedHex = null;
        for (String part : signatureHeader.split(",")) {
            String trimmed = part.trim();
            if (trimmed.startsWith("t=")) {
                try {
                    timestamp = Long.parseLong(trimmed.substring(2).trim());
                } catch (NumberFormatException e) {
                    return new VerificationResult(false, 0, "Invalid signature timestamp");
                }
            } else if (trimmed.startsWith("v1=")) {
                providedHex = trimmed.substring(3).trim().toLowerCase();
            }
        }

        if (timestamp <= 0 || providedHex == null || providedHex.length() != 64) {
            return new VerificationResult(false, timestamp, "Malformed X-Signature header");
        }
        if (Math.abs(nowEpochSeconds - timestamp) > maxSkewSeconds) {
            return new VerificationResult(false, timestamp, "Signature timestamp outside allowed skew window");
        }

        byte[] providedBytes;
        try {
            providedBytes = HEX.parseHex(providedHex);
        } catch (IllegalArgumentException e) {
            return new VerificationResult(false, timestamp, "Invalid hex encoding in signature");
        }

        byte[] expectedBytes = computeDigest(secret, timestamp, rawBody);
        if (!MessageDigest.isEqual(expectedBytes, providedBytes)) {
            return new VerificationResult(false, timestamp, "Signature mismatch");
        }
        return new VerificationResult(true, timestamp, null);
    }

    public static String sign(String secret, long timestampSeconds, byte[] rawBody) {
        byte[] digest = computeDigest(secret, timestampSeconds, rawBody);
        return "t=" + timestampSeconds + ",v1=" + HEX.formatHex(digest);
    }

    private static byte[] computeDigest(String secret, long timestampSeconds, byte[] rawBody) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((timestampSeconds + ".").getBytes(StandardCharsets.UTF_8));
            if (rawBody != null && rawBody.length > 0) {
                mac.update(rawBody);
            }
            return mac.doFinal();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 computation failed", e);
        }
    }
}
