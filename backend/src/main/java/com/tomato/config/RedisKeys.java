package com.tomato.config;

import java.util.UUID;

/**
 * Single registry for all Redis keys, streams, and pub/sub channels.
 */
public final class RedisKeys {

    public static final String RIDERS_GEO = "riders:geo";
    public static final String RIDERS_HEARTBEAT = "riders:heartbeat";
    public static final String RIDERS_DIRTY = "riders:dirty";

    public static final String DISPATCH_STREAM = "dispatch:orders";
    public static final String DISPATCH_DLQ = "dispatch:dlq";
    public static final String DISPATCH_GROUP = "dispatch-workers";
    public static final String DISPATCH_OFFER_DEADLINES = "dispatch:offer_deadlines";
    public static final String DISPATCH_RETRY_ZSET = "dispatch:retry_queue";

    public static final String TRACK_CHANNEL_PREFIX = "track:order:";
    public static final String TRACK_CHANNEL_PATTERN = "track:order:*";

    private RedisKeys() {
    }

    public static String riderMeta(UUID riderId) {
        return "rider:meta:" + riderId;
    }

    public static String dispatchOffer(UUID offerId) {
        return "dispatch:offer:" + offerId;
    }

    public static String dispatchTried(UUID orderId) {
        return "dispatch:tried:" + orderId;
    }

    public static String dispatchAssigned(UUID orderId) {
        return "dispatch:assigned:" + orderId;
    }

    public static String dispatchReconcileCooldown(UUID orderId) {
        return "dispatch:reconcile_cooldown:" + orderId;
    }

    public static String riderActiveOrders(UUID riderId) {
        return "rider:active_orders:" + riderId;
    }

    public static String riderActiveCoords(UUID riderId) {
        return "rider:active_coords:" + riderId;
    }

    public static String riderPendingOffers(UUID riderId) {
        return "rider:pending_offers:" + riderId;
    }

    public static String idempotencyOrder(UUID actorId, String key) {
        return "idem:order:" + actorId + ":" + key;
    }

    public static String trackChannel(UUID orderId) {
        return TRACK_CHANNEL_PREFIX + orderId;
    }

    public static String offerDeadlineMember(UUID offerId, UUID orderId, UUID riderId) {
        return offerId + ":" + orderId + ":" + riderId;
    }

    public static String surgeDemandCell(String cellKey) {
        return "surge:demand:" + cellKey;
    }

    public static String rateLimit(String bucket, String subject) {
        return "rl:" + bucket + ":" + subject;
    }
}
