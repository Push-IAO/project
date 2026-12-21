package com.tomato.utils;

import java.security.SecureRandom;
import java.util.UUID;

/**
 * Monotonic RFC 9562 UUIDv7 generator. Time-ordered keys prevent random B-tree splits
 * and allow Hibernate JDBC insert batching (unlike PostgreSQL IDENTITY/SERIAL).
 */
public final class UuidV7 {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Object LOCK = new Object();

    private static long lastTimestampMs = -1L;
    private static int sequence = 0;

    private UuidV7() {
    }

    public static UUID next() {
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
                sequence = RANDOM.nextInt(1 << 12);
                seq = sequence;
            }
        }

        long msb = ((ts & 0xFFFFFFFFFFFFL) << 16) | (0x7000L) | (seq & 0x0FFFL);
        long randLow = RANDOM.nextLong();
        long lsb = (randLow & 0x3FFFFFFFFFFFFFFFL) | 0x8000000000000000L;
        return new UUID(msb, lsb);
    }
}
