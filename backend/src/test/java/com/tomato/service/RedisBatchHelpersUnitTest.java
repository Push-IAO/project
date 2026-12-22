package com.tomato.service;

import com.tomato.config.RedisScripts;
import io.vertx.redis.client.Response;
import io.vertx.redis.client.ResponseType;
import io.vertx.redis.client.impl.types.BulkType;
import io.vertx.redis.client.impl.types.MultiType;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RedisBatchHelpersUnitTest {

    private static final class RecordingLuaExecutor extends RedisLuaExecutor {
        final List<String> scripts = new ArrayList<>();
        final List<List<String>> keyChunks = new ArrayList<>();
        final List<List<String>> argChunks = new ArrayList<>();
        Response nextResponse;

        @Override
        public Response eval(String script, List<String> keys, List<String> args) {
            scripts.add(script);
            keyChunks.add(new ArrayList<>(keys));
            argChunks.add(new ArrayList<>(args));
            return nextResponse;
        }
    }

    private static Response bulk(String value) {
        return BulkType.create(io.vertx.core.buffer.Buffer.buffer(value.getBytes(StandardCharsets.UTF_8)), false);
    }

    private static Response multi(List<Response> items) {
        MultiType m = MultiType.create(items.size(), false);
        for (Response item : items) {
            m.add(item);
        }
        return m;
    }

    @Test
    void seedRiderMetaBatchChunksBy100AndPassesTtlPlusCapacities() {
        RecordingLuaExecutor exec = new RecordingLuaExecutor();

        // Empty list does zero Redis calls.
        exec.seedRiderMetaBatch(List.of(), List.of(), 86_400);
        assertEquals(0, exec.scripts.size());

        // 250 riders -> exactly 3 chunked EVALSHA calls (100, 100, 50).
        List<String> keys = new ArrayList<>(250);
        List<Integer> caps = new ArrayList<>(250);
        for (int i = 0; i < 250; i++) {
            keys.add("rider:meta:" + i);
            caps.add((i % 3) + 1);
        }

        exec.seedRiderMetaBatch(keys, caps, 86_400);

        assertEquals(3, exec.scripts.size());
        assertEquals(100, exec.keyChunks.get(0).size());
        assertEquals(100, exec.keyChunks.get(1).size());
        assertEquals(50, exec.keyChunks.get(2).size());
        for (int c = 0; c < 3; c++) {
            assertEquals(RedisScripts.SEED_RIDER_META_BATCH, exec.scripts.get(c));
            assertEquals("86400", exec.argChunks.get(c).get(0));
            assertEquals(exec.keyChunks.get(c).size() + 1, exec.argChunks.get(c).size());
        }
        assertEquals("1", exec.argChunks.get(0).get(1));
        assertEquals("2", exec.argChunks.get(0).get(2));
        assertEquals("3", exec.argChunks.get(0).get(3));
        assertEquals(String.valueOf(caps.get(249)), exec.argChunks.get(2).get(50));
    }

    @Test
    void seedRiderMetaBatchRejectsMismatchedSizes() {
        RecordingLuaExecutor exec = new RecordingLuaExecutor();
        assertThrows(IllegalArgumentException.class,
                () -> exec.seedRiderMetaBatch(List.of("k1", "k2"), List.of(2), 60));
    }

    @Test
    void batchHgetallDecodesResp2FlatArraysAndEmptyHashes() {
        RecordingLuaExecutor exec = new RecordingLuaExecutor();
        // First hash has 3 fields, second hash is empty.
        Response first = multi(List.of(
                bulk("online"), bulk("1"),
                bulk("capacity"), bulk("2"),
                bulk("active_orders"), bulk("1")
        ));
        Response second = multi(List.of());
        exec.nextResponse = multi(List.of(first, second));

        List<Map<String, String>> decoded = exec.batchHgetall(List.of("rider:meta:a", "rider:meta:b"));

        assertEquals(1, exec.scripts.size());
        assertEquals(RedisScripts.BATCH_HGETALL, exec.scripts.get(0));
        assertEquals(2, decoded.size());
        assertEquals("1", decoded.get(0).get("online"));
        assertEquals("2", decoded.get(0).get("capacity"));
        assertEquals("1", decoded.get(0).get("active_orders"));
        assertTrue(decoded.get(1).isEmpty());
    }

    @Test
    void batchHgetallChunks200KeysInto2Calls() {
        RecordingLuaExecutor exec = new RecordingLuaExecutor();
        exec.nextResponse = multi(List.of());
        List<String> keys = new ArrayList<>(200);
        for (int i = 0; i < 200; i++) {
            keys.add("rider:meta:" + i);
        }

        List<Map<String, String>> decoded = exec.batchHgetall(keys);

        assertEquals(2, exec.scripts.size());
        assertEquals(100, exec.keyChunks.get(0).size());
        assertEquals(100, exec.keyChunks.get(1).size());
        assertEquals(200, decoded.size());
    }

    @Test
    void decodeHashResponseHandlesNullAndEmpty() {
        assertTrue(RedisLuaExecutor.decodeHashResponse(null).isEmpty());
        assertTrue(RedisLuaExecutor.decodeHashResponse(multi(List.of())).isEmpty());
        assertEquals(ResponseType.MULTI, multi(List.of()).type());
    }
}
