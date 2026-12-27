package com.tomato.service;

import com.tomato.config.TomatoConfig;
import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.redis.datasource.sortedset.SortedSetCommands;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

class SurgeServiceUnitTest {

    private static TomatoConfig surgeConfig(boolean enabled) {
        return new TomatoConfig() {
            @Override public JwtConfig jwt() { return null; }
            @Override public PaymentsConfig payments() { return null; }
            @Override public EvalConfig eval() { return null; }
            @Override public DispatchConfig dispatch() { return null; }
            @Override public BatchingConfig batching() { return null; }
            @Override public RateLimitConfig rateLimit() { return null; }
            @Override public AiConfig ai() { return null; }
            @Override
            public SurgeConfig surge() {
                return new SurgeConfig() {
                    @Override public boolean enabled() { return enabled; }
                    @Override public double cellSizeDegrees() { return 0.025; }
                    @Override public int demandWindowSeconds() { return 300; }
                    @Override public double maxMultiplier() { return 2.0; }
                    @Override public double batchBoostFactor() { return 0.6; }
                    @Override public double zoneRadiusKm() { return 3.0; }
                };
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static RedisDataSource throwingRedis() {
        SortedSetCommands<String, String> zset = (SortedSetCommands<String, String>) Proxy.newProxyInstance(
                SortedSetCommands.class.getClassLoader(),
                new Class<?>[]{SortedSetCommands.class},
                (p, m, args) -> { throw new RuntimeException("redis unavailable"); }
        );
        return (RedisDataSource) Proxy.newProxyInstance(
                RedisDataSource.class.getClassLoader(),
                new Class<?>[]{RedisDataSource.class},
                (p, m, args) -> "sortedSet".equals(m.getName()) ? zset : null
        );
    }

    @Test
    void currentMultiplierReturnsOneWhenSurgeDisabled() {
        SurgeService svc = new SurgeService();
        svc.config = surgeConfig(false);
        assertEquals(new BigDecimal("1.00"), svc.currentMultiplier(12.97, 77.59));
    }

    @Test
    void currentMultiplierFallsBackToOneWhenRedisUnavailable() {
        SurgeService svc = new SurgeService();
        svc.config = surgeConfig(true);
        svc.redis = throwingRedis();
        assertEquals(new BigDecimal("1.00"), svc.currentMultiplier(12.97, 77.59));
    }

    @Test
    void recordAndClearReadyDemandHandleRedisErrorsGracefully() {
        SurgeService svc = new SurgeService();
        svc.config = surgeConfig(true);
        svc.redis = throwingRedis();
        UUID orderId = UUID.randomUUID();
        assertDoesNotThrow(() -> svc.recordReadyDemand(orderId, 12.97, 77.59));
        assertDoesNotThrow(() -> svc.clearReadyDemand(orderId, 12.97, 77.59));
    }
}
