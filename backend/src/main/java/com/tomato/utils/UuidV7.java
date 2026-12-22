package com.tomato.utils;

import java.security.SecureRandom;
import java.util.UUID;

/**
 * Monotonic RFC 9562 UUIDv7 generator. Time-ordered keys prevent random B-tree splits
 * and allow Hibernate JDBC insert batching (unlike PostgreSQL IDENTITY/SERIAL).
 */
public final class UuidV7 {

    // Lazily created at runtime so Mandrel/GraalVM never embeds a SecureRandom seed in the image heap.
    private static volatile SecureRandom random;
    private static final Object LOCK = new Object();

    private static long lastTimestampMs = -1L;
    private static int sequence = 0;

    private UuidV7() {
    }

    private static SecureRandom secureRandom() {
        SecureRandom r = random;
        if (r == null) {
            synchronized (LOCK) {
                r = random;
                if (r == null) {
                    r = new SecureRandom();
                    random = r;
                }
            }
        }
        return r;
    }

    public static UUID next() {
        SecureRandom rng = secureRandom();
        long ts;
        int seq;
        synchronized (LOCK) {
            ts = System.currentTimeMillis();
            if (ts <= lastTimestampMs) {
                sequence = (sequence + 1) & 0x0FFF;
                if (sequence == 0) {
                    lastTimestampMs++;
                }
                ts = lastTimestampMs;
                seq = sequence;
            } else {
                lastTimestampMs = ts;
                sequence = rng.nextInt(1 << 12);
                seq = sequence;
            }
        }

        long msb = ((ts & 0xFFFFFFFFFFFFL) << 16) | (0x7000L) | (seq & 0x0FFFL);
        long randLow = rng.nextLong();
        long lsb = (randLow & 0x3FFFFFFFFFFFFFFFL) | 0x8000000000000000L;
        return new UUID(msb, lsb);
    }
}
