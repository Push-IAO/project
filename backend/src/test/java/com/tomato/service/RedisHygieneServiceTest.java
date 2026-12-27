package com.tomato.service;

import com.tomato.config.TomatoConfig;
import com.tomato.service.RedisHygieneService.HygieneResult;
import com.tomato.service.RedisHygieneService.MemoryUsage;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RedisHygieneServiceTest {

    private static TomatoConfig hygieneConfig(int softPct, int hardPct) {
        return new TomatoConfig() {
            @Override public JwtConfig jwt() { return null; }
            @Override public PaymentsConfig payments() { return null; }
            @Override public EvalConfig eval() { return null; }
            @Override public BatchingConfig batching() { return null; }
            @Override public SurgeConfig surge() { return null; }
            @Override public RateLimitConfig rateLimit() { return null; }
            @Override public AiConfig ai() { return null; }
            @Override
            public DispatchConfig dispatch() {
                return new DispatchConfig() {
                    @Override public int offerTtlSeconds() { return 30; }
                    @Override public int riderOfflineSeconds() { return 60; }
                    @Override public List<Double> radiiKm() { return List.of(3.0); }
                    @Override public double avgSpeedKmh() { return 25.0; }
                    @Override public double roadFactor() { return 1.35; }
                    @Override public int maxAttempts() { return 10; }
                    @Override public long prepDelayThresholdSeconds() { return 900; }
                    @Override public long dispatchDelayThresholdSeconds() { return 120; }
                    @Override public long pickupDelayThresholdSeconds() { return 600; }
                    @Override public long riderStallThresholdSeconds() { return 60; }
                    @Override public double transitDelayMultiplier() { return 1.5; }
                    @Override public boolean workerEnabled() { return true; }
                    @Override public int workerConcurrency() { return 4; }
                    @Override public long streamMaxLen() { return 2_000; }
                    @Override public long dlqMaxLen() { return 500; }
                    @Override public int maxCandidatesPerRadius() { return 200; }
                    @Override public int triedTtlSeconds() { return 300; }
                    @Override public int reconcileStuckAfterSeconds() { return 20; }
                    @Override public int reconcileBatchSize() { return 50; }
                    @Override public int reconcileCooldownSeconds() { return 60; }
                    @Override public int reconcileMaxAgeSeconds() { return 1800; }
                    @Override public boolean hygieneEnabled() { return true; }
                    @Override public int hygieneSoftThresholdPercent() { return softPct; }
                    @Override public int hygieneHardThresholdPercent() { return hardPct; }
                    @Override public int hygieneMaxScanKeys() { return 1000; }
                    @Override public int riderMetaTtlSeconds() { return 3600; }
                    @Override public int idempotencyTtlSeconds() { return 3600; }
                    @Override public int assignedTtlSeconds() { return 3600; }
                };
            }
        };
    }

    @Test
    void parseInfoMemoryReadsUsedAndMaxMemoryAndHandlesUnlimited() {
        String info = """
                # Memory
                used_memory:3900000
                used_memory_human:3.72M
                maxmemory:26214400
                maxmemory_human:25.00M
                """;
        MemoryUsage parsed = RedisHygieneService.parseInfoMemory(info);
        assertEquals(3_900_000L, parsed.usedMemory());
        assertEquals(26_214_400L, parsed.maxMemory());
        assertTrue(parsed.usagePercent() > 14.0 && parsed.usagePercent() < 16.0);

        MemoryUsage unlimited = RedisHygieneService.parseInfoMemory("used_memory:5000000\nmaxmemory:0\n");
        assertEquals(0.0, unlimited.usagePercent());
    }

    @Test
    void belowSoftThresholdDoesNothing() {
        int[] trims = {0};
        int[] purges = {0};
        RedisHygieneService svc = new RedisHygieneService() {
            @Override void trimStreams() { trims[0]++; }
            @Override int purgeSafeL1CacheKeys(int maxScanKeys) { purges[0]++; return 0; }
        };
        svc.config = hygieneConfig(70, 85);

        HygieneResult result = svc.evaluateAndClean(50, 100);
        assertFalse(result.trimmedStreams());
        assertEquals(0, result.deletedCacheKeys());
        assertEquals(0, trims[0]);
        assertEquals(0, purges[0]);
    }

    @Test
    void softThresholdTrimsStreamsWithoutPurgingKeys() {
        int[] trims = {0};
        int[] purges = {0};
        RedisHygieneService svc = new RedisHygieneService() {
            @Override void trimStreams() { trims[0]++; }
            @Override int purgeSafeL1CacheKeys(int maxScanKeys) { purges[0]++; return 99; }
        };
        svc.config = hygieneConfig(70, 85);

        HygieneResult result = svc.evaluateAndClean(75, 100);
        assertTrue(result.trimmedStreams());
        assertEquals(0, result.deletedCacheKeys());
        assertEquals(1, trims[0]);
        assertEquals(0, purges[0]);
    }

    @Test
    void hardThresholdDeletesOnlySafeL1KeysAndNeverLiveOrBusyRiderMeta() {
        Map<String, List<String>> scanResults = new HashMap<>();
        scanResults.put("idem:order:*", List.of("idem:order:a:1", "idem:order:a:2"));
        scanResults.put("dispatch:tried:*", List.of("dispatch:tried:o1"));
        scanResults.put("rider:meta:*", List.of("rider:meta:offlineIdle", "rider:meta:online", "rider:meta:offlineBusy"));

        List<String> deleted = new ArrayList<>();
        int[] trims = {0};

        RedisLuaExecutor fakeLua = new RedisLuaExecutor() {
            @Override
            public List<Map<String, String>> batchHgetall(List<String> keys) {
                List<Map<String, String>> out = new ArrayList<>();
                for (String k : keys) {
                    out.add(switch (k) {
                        case "rider:meta:offlineIdle" -> Map.of("online", "0", "active_orders", "0");
                        case "rider:meta:online" -> Map.of("online", "1", "active_orders", "0");
                        case "rider:meta:offlineBusy" -> Map.of("online", "0", "active_orders", "1");
                        default -> Map.of();
                    });
                }
                return out;
            }
        };

        RedisHygieneService svc = new RedisHygieneService() {
            @Override void trimStreams() { trims[0]++; }
            @Override List<String> scanKeys(String pattern, int maxScanKeys) {
                return scanResults.getOrDefault(pattern, List.of());
            }
            @Override void deleteKeys(List<String> keys) {
                deleted.addAll(keys);
            }
        };
        svc.config = hygieneConfig(70, 85);
        svc.lua = fakeLua;

        HygieneResult result = svc.evaluateAndClean(90, 100);
        assertTrue(result.trimmedStreams());
        assertEquals(1, trims[0]);
        assertEquals(4, result.deletedCacheKeys());
        assertTrue(deleted.contains("idem:order:a:1"));
        assertTrue(deleted.contains("idem:order:a:2"));
        assertTrue(deleted.contains("dispatch:tried:o1"));
        assertTrue(deleted.contains("rider:meta:offlineIdle"));
        assertFalse(deleted.contains("rider:meta:online"));
        assertFalse(deleted.contains("rider:meta:offlineBusy"));
    }
}
