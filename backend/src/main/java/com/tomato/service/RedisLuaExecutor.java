package com.tomato.service;

import com.tomato.config.RedisScripts;
import io.quarkus.redis.datasource.RedisDataSource;
import io.vertx.redis.client.Command;
import io.vertx.redis.client.Response;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Executes Redis Lua scripts via EVALSHA with cached SHA1 digests, falling back to EVAL on NOSCRIPT.
 * Provides chunked 1-RTT batch helpers so high-volume ops never flood the Vert.x Redis connection pool.
 */
@ApplicationScoped
public class RedisLuaExecutor {

    public static final int DEFAULT_BATCH_CHUNK_SIZE = 100;

    @Inject
    RedisDataSource redis;

    private final ConcurrentHashMap<String, String> shaCache = new ConcurrentHashMap<>();

    public Response eval(String script, List<String> keys, List<String> args) {
        String sha = shaCache.get(script);
        if (sha == null) {
            return loadAndEval(script, keys, args);
        }
        try {
            return executeSha(sha, keys, args);
        } catch (RuntimeException e) {
            String msg = e.getMessage();
            if (msg != null && msg.contains("NOSCRIPT")) {
                shaCache.remove(script);
                return loadAndEval(script, keys, args);
            }
            throw e;
        }
    }

    /**
     * Seeds rider metadata hashes in chunks of {@value #DEFAULT_BATCH_CHUNK_SIZE} keys using
     * 1 Redis connection and 1 RTT per chunk instead of concurrent per-rider HSET/EXPIRE calls.
     */
    public void seedRiderMetaBatch(List<String> metaKeys, List<Integer> capacities, int ttlSeconds) {
        if (metaKeys == null || metaKeys.isEmpty()) {
            return;
        }
        if (metaKeys.size() != capacities.size()) {
            throw new IllegalArgumentException("metaKeys and capacities must have the same size");
        }
        String ttlArg = Integer.toString(ttlSeconds);
        for (int start = 0; start < metaKeys.size(); start += DEFAULT_BATCH_CHUNK_SIZE) {
            int end = Math.min(metaKeys.size(), start + DEFAULT_BATCH_CHUNK_SIZE);
            List<String> keyChunk = metaKeys.subList(start, end);
            List<String> args = new ArrayList<>(1 + (end - start));
            args.add(ttlArg);
            for (int i = start; i < end; i++) {
                args.add(String.valueOf(capacities.get(i)));
            }
            eval(RedisScripts.SEED_RIDER_META_BATCH, keyChunk, args);
        }
    }

    /**
     * Reads multiple hashes in chunks of {@value #DEFAULT_BATCH_CHUNK_SIZE} keys using
     * 1 Redis connection and 1 RTT per chunk (eliminates Uni.join().all() pool fan-out).
     */
    public List<Map<String, String>> batchHgetall(List<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return List.of();
        }
        List<Map<String, String>> results = new ArrayList<>(keys.size());
        for (int start = 0; start < keys.size(); start += DEFAULT_BATCH_CHUNK_SIZE) {
            int end = Math.min(keys.size(), start + DEFAULT_BATCH_CHUNK_SIZE);
            List<String> keyChunk = keys.subList(start, end);
            Response resp = eval(RedisScripts.BATCH_HGETALL, keyChunk, List.of());
            for (int i = 0; i < keyChunk.size(); i++) {
                Response entry = (resp != null && i < resp.size()) ? resp.get(i) : null;
                results.add(decodeHashResponse(entry));
            }
        }
        return results;
    }

    static Map<String, String> decodeHashResponse(Response entry) {
        if (entry == null || entry.size() == 0) {
            return Map.of();
        }
        Map<String, String> map = new HashMap<>();
        // RESP3 map responses expose named keys; RESP2 Lua HGETALL returns flat [field0, val0, ...].
        if (!entry.getKeys().isEmpty()) {
            for (String key : entry.getKeys()) {
                Response val = entry.get(key);
                if (val != null) {
                    map.put(key, val.toString());
                }
            }
            return map;
        }
        int size = entry.size();
        for (int j = 0; j + 1 < size; j += 2) {
            Response k = entry.get(j);
            Response v = entry.get(j + 1);
            if (k != null && v != null) {
                map.put(k.toString(), v.toString());
            }
        }
        return map;
    }

    private Response loadAndEval(String script, List<String> keys, List<String> args) {
        String sha = redis.execute(Command.SCRIPT, "LOAD", script).toString();
        shaCache.put(script, sha);
        return executeSha(sha, keys, args);
    }

    private Response executeSha(String sha, List<String> keys, List<String> args) {
        String[] params = new String[2 + keys.size() + args.size()];
        params[0] = sha;
        params[1] = String.valueOf(keys.size());
        int idx = 2;
        for (String key : keys) {
            params[idx++] = key;
        }
        for (String arg : args) {
            params[idx++] = arg;
        }
        return redis.execute(Command.EVALSHA, params);
    }
}
