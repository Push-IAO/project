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
import com.tomato.utils.RouteBatchingScorer;
import com.tomato.utils.RouteBatchingScorer.BatchEvaluation;
import com.tomato.utils.RouteBatchingScorer.RouteLeg;
import com.tomato.utils.SurgeCalculator;
import com.tomato.utils.UuidV7;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.redis.datasource.ReactiveRedisDataSource;
import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.redis.datasource.geo.GeoSearchArgs;
import io.quarkus.redis.datasource.geo.GeoUnit;
import io.quarkus.redis.datasource.geo.GeoValue;
import io.smallrye.mutiny.Uni;
import io.vertx.redis.client.Response;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Separated transactional bean so DispatchWorkerService never bypasses the CDI @Transactional proxy.
 * Pipelines rider metadata fetches in 1 RTT and scores candidates using surge + route batching.
 */
@ApplicationScoped
public class DispatchAttemptService {

    private static final Logger LOG = Logger.getLogger(DispatchAttemptService.class);
    private static final int TRIED_SET_TTL_SECONDS = 7_200;
    private static final int PENDING_SET_TTL_SECONDS = 7_200;
    private static final int MAX_CANDIDATES_PER_RADIUS = 20;

    private record CandidateRef(UUID riderId, String rawRiderId, double distanceKm) {
    }

    private record ScoredCandidate(
            UUID riderId,
            String rawRiderId,
            double distanceKm,
            double effectiveScore,
            boolean batched,
            double detourKm,
            UUID batchGroupId,
            String stopSequence
    ) {
    }

    @Inject
    TomatoConfig config;

    @Inject
    RedisDataSource redis;

    @Inject
    ReactiveRedisDataSource reactiveRedis;

    @Inject
    RedisLuaExecutor lua;

    @Inject
    DispatchQueueService queueService;

    @Inject
    SurgeService surgeService;

    @Inject
    OrderRepository orderRepository;

    @Inject
    DispatchOfferRepository offerRepository;

    @Inject
    DelayClassificationRepository delayClassificationRepository;

    // Intentionally NOT @Transactional: keeps JDBC connections free during Redis GEO/pipeline/Lua calls.
    public void dispatchOrder(UUID orderId, int attempt) {
        OrderRepository.OrderDispatchSummary order = QuarkusTransaction.requiringNew()
                .call(() -> orderRepository.findDispatchSummary(orderId).orElse(null));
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

        BigDecimal surgeMultiplier = surgeService.currentMultiplier(order.pickupLat(), order.pickupLng());
        Set<String> tried = redis.set(String.class).smembers(RedisKeys.dispatchTried(orderId));
        RouteLeg candidateLeg = new RouteLeg(order.pickupLat(), order.pickupLng(), order.dropoffLat(), order.dropoffLng());

        for (double radiusKm : config.dispatch().radiiKm()) {
            List<GeoValue<String>> geoCandidates = redis.geo(String.class).geosearch(
                    RedisKeys.RIDERS_GEO,
                    new GeoSearchArgs<String>()
                            .fromCoordinate(order.pickupLng(), order.pickupLat())
                            .byRadius(radiusKm, GeoUnit.KM)
                            .ascending()
                            .withDistance()
                            .count(MAX_CANDIDATES_PER_RADIUS)
            );
            if (geoCandidates == null || geoCandidates.isEmpty()) {
                continue;
            }

            List<CandidateRef> eligibleRefs = new ArrayList<>(geoCandidates.size());
            List<Uni<Map<String, String>>> metaFetches = new ArrayList<>(geoCandidates.size());

            for (GeoValue<String> candidate : geoCandidates) {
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
                double distanceKm = candidate.distance() != null && candidate.distance().isPresent()
                        ? candidate.distance().getAsDouble()
                        : EtaCalculator.haversineKm(order.pickupLat(), order.pickupLng(), order.dropoffLat(), order.dropoffLng());
                eligibleRefs.add(new CandidateRef(riderId, rawRiderId, distanceKm));
                metaFetches.add(reactiveRedis.hash(String.class).hgetall(RedisKeys.riderMeta(riderId)));
            }
            if (eligibleRefs.isEmpty()) {
                continue;
            }

            // Pipeline all candidate metadata reads in 1 RTT instead of up to 20 sequential HGETALLs.
            List<Map<String, String>> metas = Uni.join().all(metaFetches).andCollectFailures().await().indefinitely();

            List<ScoredCandidate> preferred = new ArrayList<>(eligibleRefs.size());
            List<ScoredCandidate> incompatibleBusyFallback = new ArrayList<>();

            for (int i = 0; i < eligibleRefs.size(); i++) {
                CandidateRef ref = eligibleRefs.get(i);
                Map<String, String> meta = metas.get(i);
                if (meta == null || meta.isEmpty() || !"1".equals(meta.get("online"))) {
                    continue;
                }
                long lastSeenMs = parseLong(meta.get("last_seen_ms"), 0L);
                int active = (int) parseLong(meta.get("active_orders"), 0L);
                int cap = (int) parseLong(meta.get("capacity"), 0L);
                if (lastSeenMs < cutoffMs || cap <= 0 || active >= cap) {
                    continue;
                }

                if (active == 0) {
                    double score = SurgeCalculator.effectiveCandidateScore(
                            ref.distanceKm(), false, 0.0, surgeMultiplier, config.surge().batchBoostFactor());
                    preferred.add(new ScoredCandidate(ref.riderId(), ref.rawRiderId(), ref.distanceKm(), score, false, 0.0, null, "P1->D1"));
                    continue;
                }

                if (!config.batching().enabled()) {
                    incompatibleBusyFallback.add(new ScoredCandidate(ref.riderId(), ref.rawRiderId(), ref.distanceKm(), ref.distanceKm() + 10.0, false, 0.0, null, "FALLBACK"));
                    continue;
                }

                double riderLat = parseDouble(meta.get("lat"), order.pickupLat());
                double riderLng = parseDouble(meta.get("lng"), order.pickupLng());
                BatchEvaluation eval = evaluateBatchWithActiveOrder(ref.riderId(), riderLat, riderLng, candidateLeg);
                if (eval != null && eval.compatible()) {
                    double score = SurgeCalculator.effectiveCandidateScore(
                            ref.distanceKm(), true, eval.detourKm(), surgeMultiplier, config.surge().batchBoostFactor());
                    preferred.add(new ScoredCandidate(ref.riderId(), ref.rawRiderId(), ref.distanceKm(), score, true, eval.detourKm(), UuidV7.next(), eval.stopSequence()));
                } else {
                    double penaltyDetour = eval != null ? eval.detourKm() : 0.0;
                    incompatibleBusyFallback.add(new ScoredCandidate(ref.riderId(), ref.rawRiderId(), ref.distanceKm(), ref.distanceKm() + 10.0 + penaltyDetour, false, penaltyDetour, null, "FALLBACK"));
                }
            }

            preferred.sort(Comparator.comparingDouble(ScoredCandidate::effectiveScore));
            incompatibleBusyFallback.sort(Comparator.comparingDouble(ScoredCandidate::effectiveScore));

            List<ScoredCandidate> ordered = new ArrayList<>(preferred.size() + incompatibleBusyFallback.size());
            ordered.addAll(preferred);
            ordered.addAll(incompatibleBusyFallback);

            for (ScoredCandidate best : ordered) {
                UUID offerId = UuidV7.next();
                String deadlineMember = RedisKeys.offerDeadlineMember(offerId, orderId, best.riderId());
                // Stamp offer creation & TTL right before reserving so candidate scoring never eats the rider's window.
                Instant offerNow = Instant.now();
                long offerNowMs = offerNow.toEpochMilli();
                long offerExpiresAtMs = offerNowMs + (offerTtlSec * 1000L);
                Instant offerExpiresAt = Instant.ofEpochMilli(offerExpiresAtMs);

                Response reserved = lua.eval(
                        RedisScripts.RESERVE_RIDER_OFFER,
                        List.of(
                                RedisKeys.dispatchAssigned(orderId),
                                RedisKeys.riderMeta(best.riderId()),
                                RedisKeys.dispatchTried(orderId),
                                RedisKeys.DISPATCH_OFFER_DEADLINES,
                                RedisKeys.dispatchOffer(offerId)
                        ),
                        List.of(
                                best.rawRiderId(),
                                Long.toString(offerNowMs),
                                Long.toString(cutoffMs),
                                Long.toString(offerExpiresAtMs),
                                deadlineMember,
                                Integer.toString(offerTtlSec),
                                Integer.toString(TRIED_SET_TTL_SECONDS)
                        )
                );

                if (reserved == null || reserved.toInteger() != 1) {
                    continue;
                }

                DispatchOfferEntity offer = new DispatchOfferEntity();
                offer.id = offerId;
                offer.orderId = orderId;
                offer.riderId = best.riderId();
                offer.status = OfferStatus.PENDING;
                offer.distanceKm = Math.round(best.distanceKm() * 100.0) / 100.0;
                offer.batchGroupId = best.batchGroupId();
                offer.routeDetourKm = best.detourKm();
                offer.surgeMultiplier = surgeMultiplier;
                offer.expiresAt = offerExpiresAt;
                offer.createdAt = offerNow;

                boolean inserted = QuarkusTransaction.requiringNew()
                        .call(() -> offerRepository.insertPendingOfferIfAbsent(offer));
                if (inserted) {
                    // Track pending offer in Redis so idle GET /api/riders/{id}/offers skips Postgres.
                    String pendingKey = RedisKeys.riderPendingOffers(best.riderId());
                    redis.set(String.class).sadd(pendingKey, offerId.toString());
                    redis.key(String.class).expire(pendingKey, PENDING_SET_TTL_SECONDS);

                    LOG.infof("Offered order %s to rider %s (offer=%s, dist=%.2fkm, batched=%s, detour=%.2fkm, surge=%sx, ttl=%ds)",
                            orderId, best.riderId(), offerId, offer.distanceKm, best.batched(), best.detourKm(), surgeMultiplier, offerTtlSec);
                    return;
                }
                redis.sortedSet(String.class).zrem(RedisKeys.DISPATCH_OFFER_DEADLINES, deadlineMember);
                redis.key(String.class).del(RedisKeys.dispatchOffer(offerId));
            }
        }

        if (attempt < config.dispatch().maxAttempts()) {
            long backoffMs = Math.min(5_000L, 500L * attempt);
            queueService.scheduleRetry(orderId, attempt + 1, System.currentTimeMillis() + backoffMs);
        } else {
            queueService.sendToDlq(orderId, attempt, "no_eligible_rider");
            QuarkusTransaction.requiringNew().run(() -> delayClassificationRepository.upsert(
                    UuidV7.next(),
                    orderId,
                    DelayReason.DISPATCH_NO_RIDER,
                    "No online rider with available capacity was found within dispatch radii after " + attempt + " attempts.",
                    0.0,
                    now
            ));
        }
    }

    private BatchEvaluation evaluateBatchWithActiveOrder(UUID riderId, double riderLat, double riderLng, RouteLeg candidate) {
        Map<String, String> activeCoords = redis.hash(String.class).hgetall(RedisKeys.riderActiveCoords(riderId));
        if (activeCoords == null || activeCoords.isEmpty()) {
            return null;
        }
        String firstEncoded = activeCoords.values().iterator().next();
        String[] parts = firstEncoded.split("\\|");
        if (parts.length != 5) {
            return null;
        }
        try {
            RouteLeg active = new RouteLeg(
                    Double.parseDouble(parts[1]),
                    Double.parseDouble(parts[2]),
                    Double.parseDouble(parts[3]),
                    Double.parseDouble(parts[4])
            );
            return RouteBatchingScorer.evaluate(
                    riderLat, riderLng, active, candidate,
                    config.batching().maxPickupDetourKm(),
                    config.batching().maxDropoffDetourKm(),
                    config.batching().minBearingCosine(),
                    config.batching().maxDetourMinutes(),
                    config.dispatch().avgSpeedKmh(),
                    config.dispatch().roadFactor()
            );
        } catch (NumberFormatException e) {
            return null;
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
}
