package com.tomato.service;

import com.tomato.config.RedisKeys;
import com.tomato.config.TomatoConfig;
import com.tomato.dtos.OpsDtos.SurgeSnapshotResponse;
import com.tomato.utils.SurgeCalculator;
import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.redis.datasource.geo.GeoSearchArgs;
import io.quarkus.redis.datasource.geo.GeoUnit;
import io.quarkus.redis.datasource.geo.GeoValue;
import io.quarkus.redis.datasource.sortedset.ScoreRange;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Tracks real-time READY order demand per geo cell in Redis and computes
 * surge multipliers against live available riders in the zone.
 */
@ApplicationScoped
public class SurgeService {

    private static final Logger LOG = Logger.getLogger(SurgeService.class);

    @Inject
    TomatoConfig config;

    @Inject
    RedisDataSource redis;

    public void recordReadyDemand(UUID orderId, double lat, double lng) {
        if (!config.surge().enabled()) {
            return;
        }
        String cellKey = SurgeCalculator.cellKey(lat, lng, config.surge().cellSizeDegrees());
        String key = RedisKeys.surgeDemandCell(cellKey);
        long nowMs = System.currentTimeMillis();
        int windowSec = config.surge().demandWindowSeconds();
        try {
            redis.sortedSet(String.class).zadd(key, (double) nowMs, orderId.toString());
            redis.sortedSet(String.class).zremrangebyscore(key, ScoreRange.from(Double.NEGATIVE_INFINITY, (double) (nowMs - windowSec * 1000L)));
            redis.key(String.class).expire(key, windowSec);
        } catch (RuntimeException e) {
            LOG.warnf("Failed recording surge demand for order %s: %s", orderId, e.getMessage());
        }
    }

    public void clearReadyDemand(UUID orderId, double lat, double lng) {
        if (!config.surge().enabled()) {
            return;
        }
        String cellKey = SurgeCalculator.cellKey(lat, lng, config.surge().cellSizeDegrees());
        try {
            redis.sortedSet(String.class).zrem(RedisKeys.surgeDemandCell(cellKey), orderId.toString());
        } catch (RuntimeException e) {
            LOG.warnf("Failed clearing surge demand for order %s: %s", orderId, e.getMessage());
        }
    }

    public SurgeSnapshotResponse snapshot(double lat, double lng) {
        Instant now = Instant.now();
        long nowMs = now.toEpochMilli();
        String cellKey = SurgeCalculator.cellKey(lat, lng, config.surge().cellSizeDegrees());
        if (!config.surge().enabled()) {
            return new SurgeSnapshotResponse(cellKey, lat, lng, 0L, 0L, 0.0, BigDecimal.ONE.setScale(2), now);
        }

        String key = RedisKeys.surgeDemandCell(cellKey);
        long cutoffMs = nowMs - (config.surge().demandWindowSeconds() * 1000L);
        long demand = 0L;
        long availableRiders = 0L;

        try {
            redis.sortedSet(String.class).zremrangebyscore(key, ScoreRange.from(Double.NEGATIVE_INFINITY, (double) cutoffMs));
            demand = redis.sortedSet(String.class).zcard(key);

            List<GeoValue<String>> nearby = redis.geo(String.class).geosearch(
                    RedisKeys.RIDERS_GEO,
                    new GeoSearchArgs<String>()
                            .fromCoordinate(lng, lat)
                            .byRadius(config.surge().zoneRadiusKm(), GeoUnit.KM)
                            .count(200)
            );
            availableRiders = nearby != null ? nearby.size() : 0L;
        } catch (RuntimeException e) {
            LOG.warnf("Surge snapshot fallback to 1.0x for cell %s: %s", cellKey, e.getMessage());
        }

        double ratio = SurgeCalculator.demandSupplyRatio(demand, availableRiders);
        BigDecimal multiplier = SurgeCalculator.computeMultiplier(demand, availableRiders, config.surge().maxMultiplier());
        return new SurgeSnapshotResponse(cellKey, lat, lng, demand, availableRiders, Math.round(ratio * 100.0) / 100.0, multiplier, now);
    }

    public BigDecimal currentMultiplier(double lat, double lng) {
        return snapshot(lat, lng).surge_multiplier();
    }
}
