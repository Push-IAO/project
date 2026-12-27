package com.tomato.service;

import com.tomato.config.RedisKeys;
import com.tomato.config.TomatoConfig;
import com.tomato.utils.ParseUtils;
import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.scheduler.Scheduled;
import io.vertx.redis.client.Command;
import io.vertx.redis.client.Response;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Safe automatic Valkey memory-pressure guard for constrained instances (e.g., 25 MB Free tier).
 *
 * <p>NEVER invokes FLUSHDB/FLUSHALL and NEVER touches live coordination keys
 * (riders:geo, riders:heartbeat, rider:pending_offers:*, rider:active_orders:*,
 * rider:active_coords:*, dispatch:offer_deadlines, dispatch:offer:*, dispatch:retry_queue, rl:*).
 * Instead:
 * <ul>
 *   <li>At &gt;= softThreshold (default 70%): softly trims dispatch streams via XTRIM MAXLEN ~.</li>
 *   <li>At &gt;= hardThreshold (default 85%): additionally purges disposable L1 cache keys
 *       (idem:order:*, dispatch:tried:*, and offline/idle rider:meta:*).</li>
 * </ul>
 */
@ApplicationScoped
public class RedisHygieneService {

    private static final Logger LOG = Logger.getLogger(RedisHygieneService.class);
    static final int SOFT_TRIM_STREAM_LEN = 500;
    static final int SOFT_TRIM_DLQ_LEN = 100;
    private static final int DELETE_CHUNK_SIZE = 100;

    private final AtomicBoolean running = new AtomicBoolean(true);
    private final AtomicBoolean inProgress = new AtomicBoolean(false);

    @Inject
    TomatoConfig config;

    @Inject
    RedisDataSource redis;

    @Inject
    RedisLuaExecutor lua;

    public record MemoryUsage(long usedMemory, long maxMemory) {
        public double usagePercent() {
            if (maxMemory <= 0) {
                return 0.0;
            }
            return (usedMemory * 100.0) / maxMemory;
        }
    }

    public record HygieneResult(boolean trimmedStreams, int deletedCacheKeys, double usagePercent) {
    }

    void onStop(@Observes ShutdownEvent event) {
        running.set(false);
    }

    @Scheduled(every = "60s")
    public void checkMemoryAndTrim() {
        if (!running.get() || !config.dispatch().hygieneEnabled()) {
            return;
        }
        if (!inProgress.compareAndSet(false, true)) {
            return;
        }
        try {
            MemoryUsage usage = readMemoryUsage();
            if (usage.maxMemory() <= 0) {
                return;
            }
            evaluateAndClean(usage.usedMemory(), usage.maxMemory());
        } catch (RuntimeException e) {
            if (running.get()) {
                LOG.warnf("Redis hygiene check failed: %s", e.getMessage());
            }
        } finally {
            inProgress.set(false);
        }
    }

    HygieneResult evaluateAndClean(long usedMemory, long maxMemory) {
        if (maxMemory <= 0) {
            return new HygieneResult(false, 0, 0.0);
        }
        double pct = (usedMemory * 100.0) / maxMemory;
        int softPct = Math.max(10, config.dispatch().hygieneSoftThresholdPercent());
        int hardPct = Math.max(softPct, config.dispatch().hygieneHardThresholdPercent());

        if (pct < softPct) {
            return new HygieneResult(false, 0, pct);
        }

        trimStreams();
        int deleted = 0;
        if (pct >= hardPct) {
            int maxScan = Math.max(100, config.dispatch().hygieneMaxScanKeys());
            deleted = purgeSafeL1CacheKeys(maxScan);
            LOG.warnf("Valkey memory pressure %.1f%% (>= %d%%): trimmed streams and purged %d disposable L1 cache key(s)",
                    pct, hardPct, deleted);
        } else {
            LOG.warnf("Valkey memory pressure %.1f%% (>= %d%%): softly trimmed dispatch streams (orders~%d, dlq~%d)",
                    pct, softPct, SOFT_TRIM_STREAM_LEN, SOFT_TRIM_DLQ_LEN);
        }
        return new HygieneResult(true, deleted, pct);
    }

    MemoryUsage readMemoryUsage() {
        Response resp = redis.execute(Command.INFO, "memory");
        return parseInfoMemory(resp != null ? resp.toString() : "");
    }

    static MemoryUsage parseInfoMemory(String infoText) {
        long used = 0L;
        long max = 0L;
        if (infoText == null || infoText.isBlank()) {
            return new MemoryUsage(0L, 0L);
        }
        for (String raw : infoText.split("\\r?\\n")) {
            int colon = raw.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String key = raw.substring(0, colon).trim();
            String val = raw.substring(colon + 1).trim();
            if ("used_memory".equals(key)) {
                used = ParseUtils.parseLong(val, 0L);
            } else if ("maxmemory".equals(key)) {
                max = ParseUtils.parseLong(val, 0L);
            }
        }
        return new MemoryUsage(used, max);
    }

    void trimStreams() {
        redis.execute(Command.XTRIM, RedisKeys.DISPATCH_STREAM, "MAXLEN", "~", Integer.toString(SOFT_TRIM_STREAM_LEN));
        redis.execute(Command.XTRIM, RedisKeys.DISPATCH_DLQ, "MAXLEN", "~", Integer.toString(SOFT_TRIM_DLQ_LEN));
    }

    int purgeSafeL1CacheKeys(int maxScanKeys) {
        int deleted = 0;
        deleted += deleteMatchingPrefix("idem:order:*", maxScanKeys);
        deleted += deleteMatchingPrefix("dispatch:tried:*", maxScanKeys);
        deleted += deleteOfflineIdleRiderMeta(maxScanKeys);
        return deleted;
    }

    List<String> scanKeys(String pattern, int maxScanKeys) {
        List<String> collected = new ArrayList<>();
        String cursor = "0";
        do {
            Response resp = redis.execute(Command.SCAN, cursor, "MATCH", pattern, "COUNT", "200");
            if (resp == null || resp.size() < 2) {
                break;
            }
            cursor = resp.get(0).toString();
            Response batch = resp.get(1);
            for (int i = 0; i < batch.size() && collected.size() < maxScanKeys; i++) {
                collected.add(batch.get(i).toString());
            }
        } while (!"0".equals(cursor) && collected.size() < maxScanKeys);
        return collected;
    }

    void deleteKeys(List<String> keys) {
        for (int start = 0; start < keys.size(); start += DELETE_CHUNK_SIZE) {
            int end = Math.min(keys.size(), start + DELETE_CHUNK_SIZE);
            String[] chunk = keys.subList(start, end).toArray(new String[0]);
            redis.key(String.class).del(chunk);
        }
    }

    private int deleteMatchingPrefix(String pattern, int maxScanKeys) {
        List<String> keys = scanKeys(pattern, maxScanKeys);
        if (keys.isEmpty()) {
            return 0;
        }
        deleteKeys(keys);
        return keys.size();
    }

    private int deleteOfflineIdleRiderMeta(int maxScanKeys) {
        List<String> metaKeys = scanKeys("rider:meta:*", maxScanKeys);
        if (metaKeys.isEmpty()) {
            return 0;
        }
        List<Map<String, String>> metas = lua.batchHgetall(metaKeys);
        List<String> disposable = new ArrayList<>();
        for (int i = 0; i < metaKeys.size() && i < metas.size(); i++) {
            Map<String, String> meta = metas.get(i);
            if (meta == null || meta.isEmpty()) {
                continue;
            }
            String online = meta.get("online");
            long activeOrders = ParseUtils.parseLong(meta.get("active_orders"), 0L);
            if ("0".equals(online) && activeOrders <= 0) {
                disposable.add(metaKeys.get(i));
            }
        }
        if (disposable.isEmpty()) {
            return 0;
        }
        deleteKeys(disposable);
        return disposable.size();
    }
}
