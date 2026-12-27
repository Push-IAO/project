package com.tomato.service;

import com.tomato.config.RedisKeys;
import com.tomato.config.TomatoConfig;
import com.tomato.repositories.DispatchOfferRepository.ExpiredOfferRef;
import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.redis.datasource.keys.KeyCommands;
import io.quarkus.redis.datasource.set.SetCommands;
import io.quarkus.redis.datasource.sortedset.ScoreRange;
import io.quarkus.redis.datasource.sortedset.SortedSetCommands;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DispatchReliabilityUnitTest {

    private static final class FakeRedisState {
        final Set<String> deadlines = new HashSet<>();
        final Set<String> deletedKeys = new HashSet<>();
        final Set<String> assignedKeys = new HashSet<>();
        final Map<String, Set<String>> sets = new HashMap<>();

        @SuppressWarnings("unchecked")
        RedisDataSource dataSource() {
            SortedSetCommands<String, String> zset = (SortedSetCommands<String, String>) Proxy.newProxyInstance(
                    SortedSetCommands.class.getClassLoader(),
                    new Class<?>[]{SortedSetCommands.class},
                    (p, m, args) -> switch (m.getName()) {
                        case "zrangebyscore" -> new ArrayList<>(deadlines);
                        case "zrem" -> {
                            int removed = 0;
                            if (args[1] instanceof String[] arr) {
                                for (String member : arr) {
                                    if (deadlines.remove(member)) removed++;
                                }
                            } else if (args[1] instanceof String member && deadlines.remove(member)) {
                                removed++;
                            }
                            yield removed;
                        }
                        default -> null;
                    }
            );
            KeyCommands<String> keys = (KeyCommands<String>) Proxy.newProxyInstance(
                    KeyCommands.class.getClassLoader(),
                    new Class<?>[]{KeyCommands.class},
                    (p, m, args) -> switch (m.getName()) {
                        case "exists" -> assignedKeys.contains((String) args[0]);
                        case "del" -> {
                            if (args[0] instanceof String[] arr) {
                                int count = 0;
                                for (String k : arr) {
                                    deletedKeys.add(k);
                                    count++;
                                }
                                yield count;
                            }
                            deletedKeys.add((String) args[0]);
                            yield 1;
                        }
                        default -> null;
                    }
            );
            SetCommands<String, String> setCmds = (SetCommands<String, String>) Proxy.newProxyInstance(
                    SetCommands.class.getClassLoader(),
                    new Class<?>[]{SetCommands.class},
                    (p, m, args) -> switch (m.getName()) {
                        case "srem" -> {
                            Set<String> bucket = sets.get((String) args[0]);
                            if (bucket == null) yield 0;
                            int removed = 0;
                            if (args[1] instanceof String[] arr) {
                                for (String item : arr) {
                                    if (bucket.remove(item)) removed++;
                                }
                            } else if (args[1] instanceof String item && bucket.remove(item)) {
                                removed++;
                            }
                            yield removed;
                        }
                        default -> null;
                    }
            );
            return (RedisDataSource) Proxy.newProxyInstance(
                    RedisDataSource.class.getClassLoader(),
                    new Class<?>[]{RedisDataSource.class},
                    (p, m, args) -> switch (m.getName()) {
                        case "sortedSet" -> zset;
                        case "key" -> keys;
                        case "set" -> setCmds;
                        default -> null;
                    }
            );
        }
    }

    private static final class RecordingQueueService extends DispatchQueueService {
        final List<UUID> enqueued = new ArrayList<>();
        int ensureGroupCalls = 0;

        @Override
        public void enqueueOrder(UUID orderId, int attempt) {
            enqueued.add(orderId);
        }

        @Override
        public void ensureConsumerGroup() {
            ensureGroupCalls++;
        }
    }

    private static TomatoConfig testConfig(String jwtSecret) {
        return new TomatoConfig() {
            @Override
            public JwtConfig jwt() {
                return new JwtConfig() {
                    @Override public String secret() { return jwtSecret; }
                    @Override public String issuer() { return "https://tomato.test"; }
                    @Override public long ttlSeconds() { return 3600; }
                };
            }
            @Override public PaymentsConfig payments() { return null; }
            @Override public EvalConfig eval() { return null; }
            @Override
            public DispatchConfig dispatch() {
                return new DispatchConfig() {
                    @Override public int offerTtlSeconds() { return 30; }
                    @Override public int riderOfflineSeconds() { return 60; }
                    @Override public List<Double> radiiKm() { return List.of(3.0, 6.0); }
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
                    @Override public long streamMaxLen() { return 10_000; }
                    @Override public long dlqMaxLen() { return 2_000; }
                    @Override public int maxCandidatesPerRadius() { return 200; }
                    @Override public int triedTtlSeconds() { return 300; }
                    @Override public int reconcileStuckAfterSeconds() { return 20; }
                    @Override public int reconcileBatchSize() { return 50; }
                };
            }
            @Override public BatchingConfig batching() { return null; }
            @Override public SurgeConfig surge() { return null; }
            @Override public RateLimitConfig rateLimit() { return null; }
            @Override public AiConfig ai() { return null; }
        };
    }

    @Test
    void expireDueOffersKeepsRedisDeadlinesWhenDbFails() {
        UUID offerId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        String member = RedisKeys.offerDeadlineMember(offerId, orderId, riderId);

        FakeRedisState state = new FakeRedisState();
        state.deadlines.add(member);
        state.sets.put(RedisKeys.riderPendingOffers(riderId), new HashSet<>(Set.of(offerId.toString())));
        RecordingQueueService queue = new RecordingQueueService();

        DispatchWorkerService worker = new DispatchWorkerService() {
            @Override
            int persistExpiredOffers(List<UUID> offerIds, Instant now) {
                throw new RuntimeException("simulated transient DB outage");
            }
        };
        worker.config = testConfig("a-very-strong-random-test-secret-key-32+bytes");
        worker.redis = state.dataSource();
        worker.queueService = queue;

        worker.expireDueOffers(System.currentTimeMillis());

        // Deadline, offer key, and pending offer reservation must remain intact for retry.
        assertTrue(state.deadlines.contains(member));
        assertTrue(state.sets.get(RedisKeys.riderPendingOffers(riderId)).contains(offerId.toString()));
        assertTrue(state.deletedKeys.isEmpty());
        assertTrue(queue.enqueued.isEmpty());
    }

    @Test
    void expireDueOffersCleansRedisAndRequeuesOnlyAfterDbCommit() {
        UUID offerId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        String member = RedisKeys.offerDeadlineMember(offerId, orderId, riderId);

        FakeRedisState state = new FakeRedisState();
        state.deadlines.add(member);
        state.sets.put(RedisKeys.riderPendingOffers(riderId), new HashSet<>(Set.of(offerId.toString())));
        RecordingQueueService queue = new RecordingQueueService();

        DispatchWorkerService worker = new DispatchWorkerService() {
            @Override
            int persistExpiredOffers(List<UUID> offerIds, Instant now) {
                assertEquals(List.of(offerId), offerIds);
                return 1;
            }
        };
        worker.config = testConfig("a-very-strong-random-test-secret-key-32+bytes");
        worker.redis = state.dataSource();
        worker.queueService = queue;

        worker.expireDueOffers(System.currentTimeMillis());

        assertFalse(state.deadlines.contains(member));
        assertTrue(state.deletedKeys.contains(RedisKeys.dispatchOffer(offerId)));
        assertTrue(state.sets.get(RedisKeys.riderPendingOffers(riderId)).isEmpty());
        assertEquals(List.of(orderId), queue.enqueued);
    }

    @Test
    void reconcileOnceExpiresStaleOffersClearsTriedAndRequeuesUnassignedReadyOrders() {
        UUID staleOfferId = UUID.randomUUID();
        UUID staleOrderId = UUID.randomUUID();
        UUID staleRiderId = UUID.randomUUID();
        UUID stuckOrderId = UUID.randomUUID();
        UUID alreadyAssignedOrderId = UUID.randomUUID();
        String staleMember = RedisKeys.offerDeadlineMember(staleOfferId, staleOrderId, staleRiderId);

        FakeRedisState state = new FakeRedisState();
        state.deadlines.add(staleMember);
        state.sets.put(RedisKeys.riderPendingOffers(staleRiderId), new HashSet<>(Set.of(staleOfferId.toString())));
        state.assignedKeys.add(RedisKeys.dispatchAssigned(alreadyAssignedOrderId));
        RecordingQueueService queue = new RecordingQueueService();

        DispatchWorkerService worker = new DispatchWorkerService() {
            @Override
            List<ExpiredOfferRef> persistStaleExpiredOffers(Instant now, int limit) {
                return List.of(new ExpiredOfferRef(staleOfferId, staleOrderId, staleRiderId));
            }

            @Override
            List<UUID> loadStuckReadyOrderIds(Instant readyBefore, Instant now, int limit) {
                return List.of(stuckOrderId, alreadyAssignedOrderId);
            }
        };
        worker.config = testConfig("a-very-strong-random-test-secret-key-32+bytes");
        worker.redis = state.dataSource();
        worker.queueService = queue;

        worker.reconcileOnce(Instant.now());

        // Stale offer cleaned up in Redis
        assertFalse(state.deadlines.contains(staleMember));
        assertTrue(state.deletedKeys.contains(RedisKeys.dispatchOffer(staleOfferId)));
        assertTrue(state.sets.get(RedisKeys.riderPendingOffers(staleRiderId)).isEmpty());

        // Stuck order had dispatch:tried cleared and was re-queued; already-assigned order was skipped.
        assertTrue(state.deletedKeys.contains(RedisKeys.dispatchTried(stuckOrderId)));
        assertFalse(state.deletedKeys.contains(RedisKeys.dispatchTried(alreadyAssignedOrderId)));
        assertEquals(List.of(stuckOrderId), queue.enqueued);
    }

    @Test
    void handlePollErrorRecreatesConsumerGroupOnNoGroupIncludingNestedCause() {
        RecordingQueueService queue = new RecordingQueueService();
        DispatchWorkerService worker = new DispatchWorkerService();
        worker.queueService = queue;

        // Direct NOGROUP error triggers recreation immediately.
        worker.handlePollError(new RuntimeException(
                "NOGROUP No such key 'dispatch:orders' or consumer group 'dispatch-workers' in XREADGROUP with GROUP option"));
        assertEquals(1, queue.ensureGroupCalls);

        // Wrapped cause containing NOGROUP also triggers recreation.
        worker.handlePollError(new RuntimeException("redis poll failed",
                new IllegalStateException("NOGROUP consumer group missing")));
        assertEquals(2, queue.ensureGroupCalls);

        // Unrelated transient errors do not invoke ensureConsumerGroup.
        worker.handlePollError(new RuntimeException("connection reset"));
        assertEquals(2, queue.ensureGroupCalls);
    }
}
