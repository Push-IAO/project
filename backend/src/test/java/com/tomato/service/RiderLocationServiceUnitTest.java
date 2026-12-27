package com.tomato.service;

import com.tomato.advice.ApiException;
import com.tomato.dtos.RiderDtos.RiderLocationRequest;
import com.tomato.repositories.RiderRepository;
import com.tomato.repositories.RiderRepository.RiderCapacityView;
import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.redis.datasource.hash.HashCommands;
import io.vertx.redis.client.Response;
import io.vertx.redis.client.impl.types.NumberType;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RiderLocationServiceUnitTest {

    @SuppressWarnings("unchecked")
    private static RedisDataSource fakeHashRedis(Map<String, String> hash) {
        HashCommands<String, String, String> hashCmds = (HashCommands<String, String, String>) Proxy.newProxyInstance(
                HashCommands.class.getClassLoader(),
                new Class<?>[]{HashCommands.class},
                (p, m, args) -> "hgetall".equals(m.getName()) ? hash : null
        );
        return (RedisDataSource) Proxy.newProxyInstance(
                RedisDataSource.class.getClassLoader(),
                new Class<?>[]{RedisDataSource.class},
                (p, m, args) -> "hash".equals(m.getName()) ? hashCmds : null
        );
    }

    @Test
    void ingestPingColdMissLoadsCapacityFromDbAndRetriesLua() {
        UUID riderId = UUID.randomUUID();
        int[] luaCalls = {0};
        int[] dbCalls = {0};

        RiderLocationService svc = new RiderLocationService();
        svc.config = DelayClassifierServiceTest.stubConfig();
        svc.lua = new RedisLuaExecutor() {
            @Override
            public Response eval(String script, List<String> keys, List<String> args) {
                luaCalls[0]++;
                if (luaCalls[0] == 1) {
                    assertEquals("-1", args.get(7));
                    return NumberType.create(-1);
                }
                assertEquals("3", args.get(7));
                return NumberType.create(0);
            }
        };
        svc.riderRepository = new RiderRepository() {
            @Override
            public Optional<RiderCapacityView> findCapacityView(UUID id) {
                dbCalls[0]++;
                return Optional.of(new RiderCapacityView(id, 3, 0, true));
            }
        };

        var resp = svc.ingestPing(riderId, new RiderLocationRequest(12.97, 77.59, 90.0, 24.0, null));
        assertEquals("ONLINE", resp.status());
        assertEquals(2, luaCalls[0]);
        assertEquals(1, dbCalls[0]);
    }

    @Test
    void ingestPingColdMissThrows404WhenRiderMissing() {
        RiderLocationService svc = new RiderLocationService();
        svc.config = DelayClassifierServiceTest.stubConfig();
        svc.lua = new RedisLuaExecutor() {
            @Override
            public Response eval(String script, List<String> keys, List<String> args) {
                return NumberType.create(-1);
            }
        };
        svc.riderRepository = new RiderRepository() {
            @Override
            public Optional<RiderCapacityView> findCapacityView(UUID id) {
                return Optional.empty();
            }
        };

        ApiException ex = assertThrows(ApiException.class,
                () -> svc.ingestPing(UUID.randomUUID(), new RiderLocationRequest(12.97, 77.59, null, null, null)));
        assertEquals(404, ex.getStatus());
        assertEquals("RIDER_NOT_FOUND", ex.getCode());
    }

    @Test
    void getLiveMetaMarksRiderOfflineWhenHeartbeatStale() {
        UUID riderId = UUID.randomUUID();
        long staleMs = System.currentTimeMillis() - 120_000L;
        RiderLocationService svc = new RiderLocationService();
        svc.config = DelayClassifierServiceTest.stubConfig();
        svc.redis = fakeHashRedis(Map.of(
                "lat", "12.97",
                "lng", "77.59",
                "last_seen_ms", String.valueOf(staleMs),
                "online", "1",
                "capacity", "2",
                "active_orders", "1"
        ));

        var meta = svc.getLiveMeta(riderId);
        assertTrue(meta.isPresent());
        assertFalse(meta.get().online());
        assertEquals(2, meta.get().capacity());
        assertEquals(1, meta.get().activeOrders());
    }

    @Test
    void getLiveMetaReturnsEmptyWhenHashIncomplete() {
        RiderLocationService svc = new RiderLocationService();
        svc.config = DelayClassifierServiceTest.stubConfig();
        svc.redis = fakeHashRedis(Map.of("online", "1"));

        assertTrue(svc.getLiveMeta(UUID.randomUUID()).isEmpty());
    }
}
