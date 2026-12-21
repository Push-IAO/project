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
import io.vertx.redis.client.Response;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Separated transactional bean so DispatchWorkerService never bypasses the CDI @Transactional proxy
 * via self-invocation.
 */
@ApplicationScoped
public class DispatchAttemptService {

    private static final Logger LOG = Logger.getLogger(DispatchAttemptService.class);
    private static final int TRIED_SET_TTL_SECONDS = 7_200;
    private static final int MAX_CANDIDATES_PER_RADIUS = 20;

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
                redis.sortedSet(String.class).zrem(RedisKeys.DISPATCH_OFFER_DEADLINES, deadlineMember);
                redis.key(String.class).del(RedisKeys.dispatchOffer(offerId));
            }
        }

        if (attempt < config.dispatch().maxAttempts()) {
            long backoffMs = Math.min(5_000L, 500L * attempt);
            // Non-blocking retry via Redis ZSET promoted by the 1s scheduler sweep.
            queueService.scheduleRetry(orderId, attempt + 1, System.currentTimeMillis() + backoffMs);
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
}
