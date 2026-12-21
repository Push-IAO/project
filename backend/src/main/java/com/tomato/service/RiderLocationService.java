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
import com.tomato.entities.PaymentStatus;
import com.tomato.repositories.OrderRepository;
import com.tomato.repositories.RiderRepository;
import com.tomato.repositories.RiderRepository.RiderLocationSnapshot;
import com.tomato.utils.EtaCalculator;
import com.tomato.utils.EtaCalculator.EtaEstimate;
import io.quarkus.redis.datasource.ReactiveRedisDataSource;
import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.redis.datasource.sortedset.ScoreRange;
import io.quarkus.scheduler.Scheduled;
import io.smallrye.mutiny.Uni;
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
 * Normal pings take 1 Redis RTT and 0 Postgres reads (active order coords are cached in Redis).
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
    ReactiveRedisDataSource reactiveRedis;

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
        List<String> keys = List.of(RedisKeys.RIDERS_GEO, RedisKeys.RIDERS_HEARTBEAT, metaKey, RedisKeys.RIDERS_DIRTY);

        // 1-RTT fast path: Lua returns -1 only on cold miss when capacity is not cached yet.
        Response resp = lua.eval(
                RedisScripts.PING_LOCATION,
                keys,
                List.of(
                        riderId.toString(),
                        Double.toString(req.lng()),
                        Double.toString(req.lat()),
                        Long.toString(nowMs),
                        req.heading() != null ? Double.toString(req.heading()) : "0",
                        req.speed_kmh() != null ? Double.toString(req.speed_kmh()) : "0",
                        Integer.toString(META_TTL_SECONDS),
                        "-1"
                )
        );
        int activeOrders = resp != null ? resp.toInteger() : -1;

        if (activeOrders == -1) {
            RiderRepository.RiderCapacityView view = riderRepository.findCapacityView(riderId)
                    .orElseThrow(() -> ApiException.notFound("RIDER_NOT_FOUND", "Rider not found"));
            resp = lua.eval(
                    RedisScripts.PING_LOCATION,
                    keys,
                    List.of(
                            riderId.toString(),
                            Double.toString(req.lng()),
                            Double.toString(req.lat()),
                            Long.toString(nowMs),
                            req.heading() != null ? Double.toString(req.heading()) : "0",
                            req.speed_kmh() != null ? Double.toString(req.speed_kmh()) : "0",
                            Integer.toString(META_TTL_SECONDS),
                            Integer.toString(view.capacity())
                    )
            );
            activeOrders = resp != null ? resp.toInteger() : 0;
        }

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

    public void cacheActiveOrderCoords(
            UUID riderId, UUID orderId, OrderStatus status,
            double pickupLat, double pickupLng, double dropoffLat, double dropoffLng
    ) {
        String key = RedisKeys.riderActiveCoords(riderId);
        String encoded = status.name() + "|" + pickupLat + "|" + pickupLng + "|" + dropoffLat + "|" + dropoffLng;
        redis.hash(String.class).hset(key, orderId.toString(), encoded);
        redis.key(String.class).expire(key, META_TTL_SECONDS);
    }

    public void removeActiveOrderCoords(UUID riderId, UUID orderId) {
        redis.hash(String.class).hdel(RedisKeys.riderActiveCoords(riderId), orderId.toString());
    }

    // Sweeps riders silent for >= riderOfflineSeconds (default 60s) and marks them offline atomically.
    @Scheduled(every = "5s")
    @Transactional
    public void sweepOfflineRiders() {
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

    // Pipelines Redis HGETALL reads and persists dirty positions in a single PostgreSQL unnest() batch.
    @Scheduled(every = "30s")
    @Transactional
    public void flushDirtyLocations() {
        Set<String> dirtyIds;
        try {
            dirtyIds = redis.set(String.class).spop(RedisKeys.RIDERS_DIRTY, 200);
        } catch (RuntimeException e) {
            LOG.warnf("Dirty location flush skipped: %s", e.getMessage());
            return;
        }
        if (dirtyIds == null || dirtyIds.isEmpty()) {
            return;
        }

        List<UUID> riderIds = new ArrayList<>(dirtyIds.size());
        List<Uni<Map<String, String>>> fetches = new ArrayList<>(dirtyIds.size());
        for (String rawId : dirtyIds) {
            try {
                UUID riderId = UUID.fromString(rawId);
                riderIds.add(riderId);
                fetches.add(reactiveRedis.hash(String.class).hgetall(RedisKeys.riderMeta(riderId)));
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (fetches.isEmpty()) {
            return;
        }

        List<Map<String, String>> metas = Uni.join().all(fetches).andCollectFailures().await().indefinitely();
        List<RiderLocationSnapshot> snapshots = new ArrayList<>(riderIds.size());
        for (int i = 0; i < riderIds.size(); i++) {
            Map<String, String> meta = metas.get(i);
            if (meta != null && meta.containsKey("lat") && meta.containsKey("lng")) {
                long lastSeenMs = parseLong(meta.get("last_seen_ms"), System.currentTimeMillis());
                snapshots.add(new RiderLocationSnapshot(
                        riderIds.get(i),
                        parseDouble(meta.get("lat"), 0.0),
                        parseDouble(meta.get("lng"), 0.0),
                        Instant.ofEpochMilli(lastSeenMs)
                ));
            }
        }
        if (!snapshots.isEmpty()) {
            riderRepository.batchUpdateLastLocations(snapshots);
        }
    }

    private void publishActiveOrderUpdates(UUID riderId, double lat, double lng, Instant now) {
        String coordsKey = RedisKeys.riderActiveCoords(riderId);
        Map<String, String> cached = redis.hash(String.class).hgetall(coordsKey);

        double speed = config.dispatch().avgSpeedKmh();
        double factor = config.dispatch().roadFactor();

        if (cached != null && !cached.isEmpty()) {
            for (Map.Entry<String, String> entry : cached.entrySet()) {
                String[] parts = entry.getValue().split("\\|");
                if (parts.length != 5) {
                    continue;
                }
                try {
                    UUID orderId = UUID.fromString(entry.getKey());
                    OrderStatus status = OrderStatus.valueOf(parts[0]);
                    double pLat = Double.parseDouble(parts[1]);
                    double pLng = Double.parseDouble(parts[2]);
                    double dLat = Double.parseDouble(parts[3]);
                    double dLng = Double.parseDouble(parts[4]);
                    emitLocationEvent(orderId, status, PaymentStatus.SUCCEEDED, riderId, lat, lng, pLat, pLng, dLat, dLng, speed, factor, now);
                } catch (IllegalArgumentException ignored) {
                }
            }
            return;
        }

        // Cold cache fallback: warm Redis active order coords from Postgres once.
        List<OrderRepository.ActiveRiderOrder> activeOrders = orderRepository.findActiveOrdersByRider(riderId);
        for (OrderRepository.ActiveRiderOrder order : activeOrders) {
            cacheActiveOrderCoords(riderId, order.id(), order.status(),
                    order.pickupLat(), order.pickupLng(), order.dropoffLat(), order.dropoffLng());
            emitLocationEvent(order.id(), order.status(), order.paymentStatus(), riderId, lat, lng,
                    order.pickupLat(), order.pickupLng(), order.dropoffLat(), order.dropoffLng(), speed, factor, now);
        }
    }

    private void emitLocationEvent(
            UUID orderId, OrderStatus status, PaymentStatus paymentStatus, UUID riderId,
            double lat, double lng, double pickupLat, double pickupLng, double dropoffLat, double dropoffLng,
            double speed, double factor, Instant now
    ) {
        EtaEstimate eta = status == OrderStatus.READY
                ? EtaCalculator.estimatePickupAndDropoff(lat, lng, pickupLat, pickupLng, dropoffLat, dropoffLng, speed, factor, now)
                : EtaCalculator.estimateSingleLeg(lat, lng, dropoffLat, dropoffLng, speed, factor, now);

        trackingHub.publish(new OrderTrackingEvent(
                "location", orderId, status, paymentStatus, riderId,
                lat, lng, true, eta.etaSeconds(), eta.etaAt(), now
        ));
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
