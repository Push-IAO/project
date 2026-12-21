package com.tomato.service;

import io.quarkus.redis.datasource.RedisDataSource;
import io.vertx.redis.client.Command;
import io.vertx.redis.client.Response;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Executes Redis Lua scripts via EVALSHA with cached SHA1 digests, falling back to EVAL on NOSCRIPT.
 */
@ApplicationScoped
public class RedisLuaExecutor {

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
