package com.tomato.service;

import com.tomato.config.RedisKeys;
import com.tomato.config.RedisScripts;
import com.tomato.config.TomatoConfig;
import com.tomato.entities.DelayReason;
import com.tomato.entities.DispatchOfferEntity;
import com.tomato.entities.OfferStatus;
import com.tomato.entities.OrderStatus;
import com.tomato.repositories.DelayClassificationRepository;
import com.tomato.repositories.DispatchOfferRepository;
import com.tomato.repositories.OrderRepository;
import com.tomato.utils.EtaCalculator;
import com.tomato.utils.UuidV7;
import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.redis.datasource.geo.GeoSearchArgs;
import io.quarkus.redis.datasource.geo.GeoUnit;
import io.quarkus.redis.datasource.geo.GeoValue;
import io.quarkus.redis.datasource.sortedset.ScoreRange;
import io.quarkus.redis.datasource.stream.StreamMessage;
import io.quarkus.redis.datasource.stream.XReadGroupArgs;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.scheduler.Scheduled;
import io.vertx.redis.client.Response;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Async background dispatch worker consuming Redis Stream `dispatch:orders`.
 * Searches nearest available riders in expanding radii, reserves capacity atomically via Lua,
 * persists offers with a 30s TTL, and sweeps expired offers every second to retry the next rider.
 */
@ApplicationScoped
public class DispatchWorkerService {

    private static final Logger LOG = Logger.getLogger(DispatchWorkerService.class);
    private static final int TRIED_SET_TTL_SECONDS = 7_200;
    private static final int MAX_CANDIDATES_PER_RADIUS = 20;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final String consumerName = "worker-" + UUID.randomUUID().toString().substring(0, 8);
    private ExecutorService workerExecutor;

    @Inject
    TomatoConfig config;

    @Inject
    RedisDataSource redis;

    @Inject
    RedisLuaExecutor lua;

    @Inject
    DispatchQueueService queueService;

    @Inject
    OrderRepository orderRepository;

    @Inject
    DispatchOfferRepository offerRepository;

    @Inject
    DelayClassificationRepository delayClassificationRepository;

    void onStart(@Observes StartupEvent event) {
        if (!config.dispatch().workerEnabled()) {
            return;
        }
        running.set(true);
        workerExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "tomato-dispatch-worker");
            t.setDaemon(true);
            return t;
        });
        workerExecutor.submit(this::consumeLoop);
    }

    void onStop(@Observes ShutdownEvent event) {
        running.set(false);
        if (workerExecutor != null) {
            workerExecutor.shutdownNow();
        }
    }

    private void consumeLoop() {
        queueService.ensureConsumerGroup();
        while (running.get() && !Thread.currentThread().isInterrupted()) {
            try {
                List<StreamMessage<String, String, String>> messages = redis.stream(String.class).xreadgroup(
                        RedisKeys.DISPATCH_GROUP,
                        consumerName,
                        Map.of(RedisKeys.DISPATCH_STREAM, ">"),
                        new XReadGroupArgs().count(10).block(Duration.ofSeconds(1))
                );
                if (messages == null || messages.isEmpty()) {
                    continue;
                }
                for (StreamMessage<String, String, String> msg : messages) {
                    processMessage(msg);
                }
            } catch (RuntimeException e) {
                if (!running.get()) {
                    break;
                }
                LOG.warnf("Dispatch worker poll error: %s", e.getMessage());
                sleepQuietly(500);
            }
        }
    }

    void processMessage(StreamMessage<String, String, String> msg) {
        Map<String, String> payload = msg.payload();
        String rawOrderId = payload.get("order_id");
        int attempt = parseInt(payload.get("attempt"), 1);
        long notBeforeMs = parseLong(payload.get("not_before_ms"), 0L);

        if (rawOrderId == null) {
            ack(msg.id());
            return;
        }
        UUID orderId;
        try {
            orderId = UUID.fromString(rawOrderId);
        } catch (IllegalArgumentException e) {
            ack(msg.id());
            return;
        }

        long nowMs = System.currentTimeMillis();
        if (notBeforeMs > nowMs) {
            // Re-enqueue deferred retries briefly after sleeping so stream stays non-blocking.
            sleepQuietly(Math.min(notBeforeMs - nowMs, 250L));
        }

        try {
            dispatchOrder(orderId, attempt);
        } catch (RuntimeException e) {
            LOG.errorf(e, "Failed dispatching order %s (attempt %d)", orderId, attempt);
            if (attempt < config.dispatch().maxAttempts()) {
                queueService.enqueueOrder(orderId, attempt + 1, System.currentTimeMillis() + 1_000L);
            } else {
                queueService.sendToDlq(orderId, attempt, "exception:" + e.getMessage());
            }
        } finally {
            ack(msg.id());
        }
    }

    @Transactional
    public void dispatchOrder(UUID orderId, int attempt) {
        OrderRepository.OrderDispatchSummary order = orderRepository.findDispatchSummary(orderId).orElse(null);
        if (order == null || order.status() != OrderStatus.READY || order.riderId() != null) {
            return;
        }

        if (redis.key(String.class).exists(RedisKeys.dispatchAssigned(orderId))) {
            return;
        }

        Instant now = Instant.now();
        long nowMs = now.toEpochMilli();
        long cutoffMs = nowMs - (config.dispatch().riderOfflineSeconds() * 1000L);
        int offerTtlSec = config.dispatch().offerTtlSeconds();
        long expiresAtMs = nowMs + (offerTtlSec * 1000L);
        Instant expiresAt = Instant.ofEpochMilli(expiresAtMs);

        Set<String> tried = redis.set(String.class).smembers(RedisKeys.dispatchTried(orderId));

        for (double radiusKm : config.dispatch().radiiKm()) {
            List<GeoValue<String>> candidates = redis.geo(String.class).geosearch(
                    RedisKeys.RIDERS_GEO,
                    new GeoSearchArgs<String>()
                            .fromCoordinate(order.pickupLng(), order.pickupLat())
                            .byRadius(radiusKm, GeoUnit.KM)
                            .ascending()
                            .withDistance()
                            .count(MAX_CANDIDATES_PER_RADIUS)
            );
            if (candidates == null || candidates.isEmpty()) {
                continue;
            }
            for (GeoValue<String> candidate : candidates) {
                String rawRiderId = candidate.member();
                if (tried != null && tried.contains(rawRiderId)) {
                    continue;
                }
                UUID riderId;
                try {
                    riderId = UUID.fromString(rawRiderId);
                } catch (IllegalArgumentException e) {
                    continue;
                }

                UUID offerId = UuidV7.next();
                String deadlineMember = RedisKeys.offerDeadlineMember(offerId, orderId, riderId);

                Response reserved = lua.eval(
                        RedisScripts.RESERVE_RIDER_OFFER,
                        List.of(
                                RedisKeys.dispatchAssigned(orderId),
                                RedisKeys.riderMeta(riderId),
                                RedisKeys.dispatchTried(orderId),
                                RedisKeys.DISPATCH_OFFER_DEADLINES,
                                RedisKeys.dispatchOffer(offerId)
                        ),
                        List.of(
                                rawRiderId,
                                Long.toString(nowMs),
                                Long.toString(cutoffMs),
                                Long.toString(expiresAtMs),
                                deadlineMember,
                                Integer.toString(offerTtlSec),
                                Integer.toString(TRIED_SET_TTL_SECONDS)
                        )
                );

                if (reserved == null || reserved.toInteger() != 1) {
                    continue;
                }

                double distanceKm = candidate.distance() != null && candidate.distance().isPresent()
                        ? candidate.distance().getAsDouble()
                        : EtaCalculator.haversineKm(order.pickupLat(), order.pickupLng(), order.dropoffLat(), order.dropoffLng());

                DispatchOfferEntity offer = new DispatchOfferEntity();
                offer.id = offerId;
                offer.orderId = orderId;
                offer.riderId = riderId;
                offer.status = OfferStatus.PENDING;
                offer.distanceKm = Math.round(distanceKm * 100.0) / 100.0;
                offer.expiresAt = expiresAt;
                offer.createdAt = now;

                if (offerRepository.insertPendingOfferIfAbsent(offer)) {
                    LOG.infof("Offered order %s to rider %s (offer=%s, dist=%.2fkm, ttl=%ds)",
                            orderId, riderId, offerId, offer.distanceKm, offerTtlSec);
                    return;
                }
                // Roll back Redis deadline marker if DB already had an active pending offer.
                redis.sortedSet(String.class).zrem(RedisKeys.DISPATCH_OFFER_DEADLINES, deadlineMember);
                redis.key(String.class).del(RedisKeys.dispatchOffer(offerId));
            }
        }

        // No eligible rider found in any radius.
        if (attempt < config.dispatch().maxAttempts()) {
            long backoffMs = Math.min(5_000L, 500L * attempt);
            queueService.enqueueOrder(orderId, attempt + 1, System.currentTimeMillis() + backoffMs);
        } else {
            queueService.sendToDlq(orderId, attempt, "no_eligible_rider");
            delayClassificationRepository.upsert(
                    UuidV7.next(),
                    orderId,
                    DelayReason.DISPATCH_NO_RIDER,
                    "No online rider with available capacity was found within dispatch radii after " + attempt + " attempts.",
                    0.0,
                    now
            );
        }
    }

    // Sweeps expired 30s offers every second and re-enqueues unassigned READY orders to the next rider.
    @Scheduled(every = "1s")
    @Transactional
    void sweepExpiredOffers() {
        if (!config.dispatch().workerEnabled()) {
            return;
        }
        long nowMs = System.currentTimeMillis();
        List<String> due;
        try {
            due = redis.sortedSet(String.class)
                    .zrangebyscore(RedisKeys.DISPATCH_OFFER_DEADLINES, ScoreRange.from(Double.NEGATIVE_INFINITY, (double) nowMs));
        } catch (RuntimeException e) {
            return;
        }
        if (due == null || due.isEmpty()) {
            return;
        }

        List<UUID> expiredOfferIds = new ArrayList<>(due.size());
        List<UUID> ordersToRetry = new ArrayList<>(due.size());

        for (String member : due) {
            // Atomically claim the deadline entry so parallel nodes never double-process it.
            if (redis.sortedSet(String.class).zrem(RedisKeys.DISPATCH_OFFER_DEADLINES, member) == 0) {
                continue;
            }
            String[] parts = member.split(":");
            if (parts.length != 3) {
                continue;
            }
            try {
                UUID offerId = UUID.fromString(parts[0]);
                UUID orderId = UUID.fromString(parts[1]);
                expiredOfferIds.add(offerId);
                ordersToRetry.add(orderId);
                redis.key(String.class).del(RedisKeys.dispatchOffer(offerId));
            } catch (IllegalArgumentException ignored) {
            }
        }

        if (expiredOfferIds.isEmpty()) {
            return;
        }

        int updated = offerRepository.batchExpireOffers(expiredOfferIds, Instant.ofEpochMilli(nowMs));
        if (updated > 0) {
            LOG.infof("Expired %d dispatch offer(s); re-enqueueing orders", updated);
        }
        for (UUID orderId : ordersToRetry) {
            if (!redis.key(String.class).exists(RedisKeys.dispatchAssigned(orderId))) {
                queueService.enqueueOrder(orderId, 1);
            }
        }
    }

    private void ack(String messageId) {
        try {
            redis.stream(String.class).xack(RedisKeys.DISPATCH_STREAM, RedisKeys.DISPATCH_GROUP, messageId);
        } catch (RuntimeException ignored) {
        }
    }

    private static int parseInt(String raw, int fallback) {
        if (raw == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw);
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

    private static void sleepQuietly(long ms) {
        if (ms <= 0) {
            return;
        }
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
