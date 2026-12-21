package com.tomato.service;

import com.tomato.advice.ApiException;
import com.tomato.config.RedisKeys;
import com.tomato.config.RedisScripts;
import com.tomato.config.TomatoConfig;
import com.tomato.dtos.OrderDtos.OrderTrackingEvent;
import com.tomato.dtos.RiderDtos.LiveRiderMeta;
import com.tomato.dtos.RiderDtos.RiderLocationRequest;
import com.tomato.dtos.RiderDtos.RiderLocationResponse;
import com.tomato.entities.OrderStatus;
import com.tomato.repositories.OrderRepository;
import com.tomato.repositories.RiderRepository;
import com.tomato.repositories.RiderRepository.RiderLocationSnapshot;
import com.tomato.utils.EtaCalculator;
import com.tomato.utils.EtaCalculator.EtaEstimate;
import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.redis.datasource.sortedset.ScoreRange;
import io.quarkus.scheduler.Scheduled;
import io.vertx.redis.client.Response;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * High-frequency rider location ingestion backed by Redis GEO + HASH + heartbeat ZSET.
 * Postgres is only updated via periodic dirty batch flushes and offline eviction sweeps.
 */
@ApplicationScoped
public class RiderLocationService {

    private static final Logger LOG = Logger.getLogger(RiderLocationService.class);
    private static final int META_TTL_SECONDS = 86_400;

    @Inject
    TomatoConfig config;

    @Inject
    RedisDataSource redis;

    @Inject
    RedisLuaExecutor lua;

    @Inject
    RiderRepository riderRepository;

    @Inject
    OrderRepository orderRepository;

    @Inject
    TrackingHubService trackingHub;

    public RiderLocationResponse ingestPing(UUID riderId, RiderLocationRequest req) {
        Instant now = Instant.now();
        long nowMs = now.toEpochMilli();
        String metaKey = RedisKeys.riderMeta(riderId);

        // Cold-start capacity lookup from Postgres only if Redis hash does not know capacity yet.
        int fallbackCapacity = 2;
        if (redis.hash(String.class).hget(metaKey, "capacity") == null) {
            RiderRepository.RiderCapacityView view = riderRepository.findCapacityView(riderId)
                    .orElseThrow(() -> ApiException.notFound("RIDER_NOT_FOUND", "Rider not found"));
            fallbackCapacity = view.capacity();
            redis.hash(String.class).hset(metaKey, Map.of(
                    "capacity", String.valueOf(view.capacity()),
                    "active_orders", String.valueOf(view.activeOrders())
            ));
        }

        Response resp = lua.eval(
                RedisScripts.PING_LOCATION,
                List.of(RedisKeys.RIDERS_GEO, RedisKeys.RIDERS_HEARTBEAT, metaKey, RedisKeys.RIDERS_DIRTY),
                List.of(
                        riderId.toString(),
                        Double.toString(req.lng()),
                        Double.toString(req.lat()),
                        Long.toString(nowMs),
                        req.heading() != null ? Double.toString(req.heading()) : "0",
                        req.speed_kmh() != null ? Double.toString(req.speed_kmh()) : "0",
                        Integer.toString(fallbackCapacity),
                        Integer.toString(META_TTL_SECONDS)
                )
        );
        int activeOrders = resp != null ? resp.toInteger() : 0;

        if (activeOrders > 0) {
            publishActiveOrderUpdates(riderId, req.lat(), req.lng(), now);
        }

        return new RiderLocationResponse(riderId, "ONLINE", req.lat(), req.lng(), now, activeOrders);
    }

    public Optional<LiveRiderMeta> getLiveMeta(UUID riderId) {
        Map<String, String> map = redis.hash(String.class).hgetall(RedisKeys.riderMeta(riderId));
        if (map == null || map.isEmpty() || !map.containsKey("lat") || !map.containsKey("lng")) {
            return Optional.empty();
        }
        long lastSeenMs = parseLong(map.get("last_seen_ms"), 0L);
        long cutoffMs = System.currentTimeMillis() - (config.dispatch().riderOfflineSeconds() * 1000L);
        boolean online = "1".equals(map.get("online")) && lastSeenMs >= cutoffMs;
        return Optional.of(new LiveRiderMeta(
                riderId,
                parseDouble(map.get("lat"), 0.0),
                parseDouble(map.get("lng"), 0.0),
                lastSeenMs,
                online,
                (int) parseLong(map.get("capacity"), 0L),
                (int) parseLong(map.get("active_orders"), 0L)
        ));
    }

    public void syncCapacityToRedis(UUID riderId, int capacity, int activeOrders) {
        String metaKey = RedisKeys.riderMeta(riderId);
        redis.hash(String.class).hset(metaKey, Map.of(
                "capacity", String.valueOf(capacity),
                "active_orders", String.valueOf(activeOrders)
        ));
        redis.key(String.class).expire(metaKey, META_TTL_SECONDS);
    }

    // Sweeps riders silent for >= riderOfflineSeconds (default 60s) and marks them offline atomically.
    @Scheduled(every = "5s")
    @Transactional
    void sweepOfflineRiders() {
        long cutoffMs = System.currentTimeMillis() - (config.dispatch().riderOfflineSeconds() * 1000L);
        List<String> staleIds;
        try {
            staleIds = redis.sortedSet(String.class)
                    .zrangebyscore(RedisKeys.RIDERS_HEARTBEAT, ScoreRange.from(Double.NEGATIVE_INFINITY, (double) cutoffMs));
        } catch (RuntimeException e) {
            LOG.warnf("Offline rider sweep skipped: %s", e.getMessage());
            return;
        }
        if (staleIds == null || staleIds.isEmpty()) {
            return;
        }
        List<UUID> evicted = new ArrayList<>(staleIds.size());
        for (String rawId : staleIds) {
            UUID riderId;
            try {
                riderId = UUID.fromString(rawId);
            } catch (IllegalArgumentException e) {
                continue;
            }
            Response result = lua.eval(
                    RedisScripts.EVICT_OFFLINE_RIDER,
                    List.of(RedisKeys.RIDERS_GEO, RedisKeys.RIDERS_HEARTBEAT, RedisKeys.riderMeta(riderId)),
                    List.of(rawId, Long.toString(cutoffMs))
            );
            if (result != null && result.toInteger() == 1) {
                evicted.add(riderId);
            }
        }
        if (!evicted.isEmpty()) {
            riderRepository.batchSetOnline(evicted, false);
            LOG.infof("Marked %d silent rider(s) offline", evicted.size());
        }
    }

    // Periodically persists last-known positions of pinged riders to Postgres in a single unnest() batch.
    @Scheduled(every = "30s")
    @Transactional
    void flushDirtyLocations() {
        Set<String> dirtyIds;
        try {
            dirtyIds = redis.set(String.class).spop(RedisKeys.RIDERS_DIRTY, 200);
        } catch (RuntimeException e) {
            return;
        }
        if (dirtyIds == null || dirtyIds.isEmpty()) {
            return;
        }
        List<RiderLocationSnapshot> snapshots = new ArrayList<>(dirtyIds.size());
        for (String rawId : dirtyIds) {
            try {
                UUID riderId = UUID.fromString(rawId);
                Map<String, String> meta = redis.hash(String.class).hgetall(RedisKeys.riderMeta(riderId));
                if (meta != null && meta.containsKey("lat") && meta.containsKey("lng")) {
                    long lastSeenMs = parseLong(meta.get("last_seen_ms"), System.currentTimeMillis());
                    snapshots.add(new RiderLocationSnapshot(
                            riderId,
                            parseDouble(meta.get("lat"), 0.0),
                            parseDouble(meta.get("lng"), 0.0),
                            Instant.ofEpochMilli(lastSeenMs)
                    ));
                }
            } catch (RuntimeException ignored) {
            }
        }
        if (!snapshots.isEmpty()) {
            riderRepository.batchUpdateLastLocations(snapshots);
        }
    }

    private void publishActiveOrderUpdates(UUID riderId, double lat, double lng, Instant now) {
        List<OrderRepository.ActiveRiderOrder> activeOrders = orderRepository.findActiveOrdersByRider(riderId);
        double speed = config.dispatch().avgSpeedKmh();
        double factor = config.dispatch().roadFactor();

        for (OrderRepository.ActiveRiderOrder order : activeOrders) {
            EtaEstimate eta = order.status() == OrderStatus.READY
                    ? EtaCalculator.estimatePickupAndDropoff(lat, lng, order.pickupLat(), order.pickupLng(),
                    order.dropoffLat(), order.dropoffLng(), speed, factor, now)
                    : EtaCalculator.estimateSingleLeg(lat, lng, order.dropoffLat(), order.dropoffLng(),
                    speed, factor, now);

            trackingHub.publish(new OrderTrackingEvent(
                    "location",
                    order.id(),
                    order.status(),
                    order.paymentStatus(),
                    riderId,
                    lat,
                    lng,
                    true,
                    eta.etaSeconds(),
                    eta.etaAt(),
                    now
            ));
        }
    }

    private static double parseDouble(String raw, double fallback) {
        if (raw == null) {
            return fallback;
        }
        try {
            return Double.parseDouble(raw);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static long parseLong(String raw, long fallback) {
        if (raw == null) {
            return fallback;
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
