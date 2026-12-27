package com.tomato.service;

import com.tomato.config.RedisKeys;
import com.tomato.config.TomatoConfig;
import com.tomato.repositories.DispatchOfferRepository.ExpiredOfferRef;
import com.tomato.repositories.OrderRepository.StuckOrderRef;
import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.redis.datasource.keys.KeyCommands;
import io.quarkus.redis.datasource.set.SetCommands;
import io.quarkus.redis.datasource.sortedset.ScoreRange;
import io.quarkus.redis.datasource.sortedset.SortedSetCommands;
import io.quarkus.redis.datasource.stream.StreamCommands;
import io.quarkus.redis.datasource.stream.StreamMessage;
import io.quarkus.redis.datasource.value.ValueCommands;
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
        final Map<String, String> values = new HashMap<>();
        long onlineRiders = 1L;

        @SuppressWarnings("unchecked")
        RedisDataSource dataSource() {
            SortedSetCommands<String, String> zset = (SortedSetCommands<String, String>) Proxy.newProxyInstance(
                    SortedSetCommands.class.getClassLoader(),
                    new Class<?>[]{SortedSetCommands.class},
                    (p, m, args) -> switch (m.getName()) {
                        case "zrangebyscore" -> new ArrayList<>(deadlines);
                        case "zcount" -> onlineRiders;
                        case "zcard" -> (long) deadlines.size();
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
            ValueCommands<String, String> valueCmds = (ValueCommands<String, String>) Proxy.newProxyInstance(
                    ValueCommands.class.getClassLoader(),
                    new Class<?>[]{ValueCommands.class},
                    (p, m, args) -> switch (m.getName()) {
                        case "setGet" -> {
                            String key = (String) args[0];
                            String val = (String) args[1];
                            String prev = values.get(key);
                            if (prev == null) {
                                values.put(key, val);
                            }
                            yield prev;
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
                        case "value" -> valueCmds;
                        default -> null;
                    }
            );
        }
    }

    private static class RecordingQueueService extends DispatchQueueService {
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
                    @Override public long streamMaxLen() { return 2_000; }
                    @Override public long dlqMaxLen() { return 500; }
                    @Override public int maxCandidatesPerRadius() { return 200; }
                    @Override public int triedTtlSeconds() { return 300; }
                    @Override public int reconcileStuckAfterSeconds() { return 20; }
                    @Override public int reconcileBatchSize() { return 50; }
                    @Override public int reconcileCooldownSeconds() { return 60; }
                    @Override public int reconcileMaxAgeSeconds() { return 1800; }
                    @Override public boolean hygieneEnabled() { return true; }
                    @Override public int hygieneSoftThresholdPercent() { return 70; }
                    @Override public int hygieneHardThresholdPercent() { return 85; }
                    @Override public int hygieneMaxScanKeys() { return 1000; }
                    @Override public int riderMetaTtlSeconds() { return 3600; }
                    @Override public int idempotencyTtlSeconds() { return 3600; }
                    @Override public int assignedTtlSeconds() { return 3600; }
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

        Instant now = Instant.now();
        DispatchWorkerService worker = new DispatchWorkerService() {
            @Override
            List<ExpiredOfferRef> persistStaleExpiredOffers(Instant ts, int limit) {
                return List.of(new ExpiredOfferRef(staleOfferId, staleOrderId, staleRiderId));
            }

            @Override
            List<StuckOrderRef> loadStuckReadyOrders(Instant readyAfter, Instant readyBefore, Instant ts, int limit) {
                return List.of(
                        new StuckOrderRef(stuckOrderId, ts.minusSeconds(30)),
                        new StuckOrderRef(alreadyAssignedOrderId, ts.minusSeconds(25))
                );
            }
        };
        worker.config = testConfig("a-very-strong-random-test-secret-key-32+bytes");
        worker.redis = state.dataSource();
        worker.queueService = queue;

        worker.reconcileOnce(now);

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
    void reconcileOnceSkipsReadyOrdersAndIdleDbWhenNoRidersOnline() {
        FakeRedisState state = new FakeRedisState();
        state.onlineRiders = 0L;
        RecordingQueueService queue = new RecordingQueueService();
        int[] staleCalls = {0};
        int[] stuckCalls = {0};

        DispatchWorkerService worker = new DispatchWorkerService() {
            @Override
            List<ExpiredOfferRef> persistStaleExpiredOffers(Instant now, int limit) {
                staleCalls[0]++;
                return List.of();
            }

            @Override
            List<StuckOrderRef> loadStuckReadyOrders(Instant readyAfter, Instant readyBefore, Instant now, int limit) {
                stuckCalls[0]++;
                return List.of();
            }
        };
        worker.config = testConfig("a-very-strong-random-test-secret-key-32+bytes");
        worker.redis = state.dataSource();
        worker.queueService = queue;

        Instant now = Instant.now();
        // First idle tick runs stale-offer DB sweep once (boot healing), then skips READY scan.
        worker.reconcileOnce(now);
        assertEquals(1, staleCalls[0]);
        assertEquals(0, stuckCalls[0]);
        assertTrue(queue.enqueued.isEmpty());

        // Subsequent idle tick hits zero DB queries so Neon can scale to zero.
        worker.reconcileOnce(now.plusSeconds(15));
        assertEquals(1, staleCalls[0]);
        assertEquals(0, stuckCalls[0]);

        // Once a rider comes online, both stale-offer and stuck-order scans resume immediately.
        state.onlineRiders = 2L;
        worker.reconcileOnce(now.plusSeconds(30));
        assertEquals(2, staleCalls[0]);
        assertEquals(1, stuckCalls[0]);
    }

    @Test
    void reconcileOnceAppliesCooldownAndAdvancesCursorAcrossFullPages() {
        UUID order1 = UUID.randomUUID();
        UUID order2 = UUID.randomUUID();
        FakeRedisState state = new FakeRedisState();
        state.onlineRiders = 3L;
        RecordingQueueService queue = new RecordingQueueService();
        List<Instant> seenAfter = new ArrayList<>();
        Instant now = Instant.now();
        Instant firstReadyAt = now.minusSeconds(120);

        TomatoConfig smallBatchConfig = new TomatoConfig() {
            @Override public JwtConfig jwt() { return testConfig("a-very-strong-random-test-secret-key-32+bytes").jwt(); }
            @Override public PaymentsConfig payments() { return null; }
            @Override public EvalConfig eval() { return null; }
            @Override public BatchingConfig batching() { return null; }
            @Override public SurgeConfig surge() { return null; }
            @Override public RateLimitConfig rateLimit() { return null; }
            @Override public AiConfig ai() { return null; }
            @Override
            public DispatchConfig dispatch() {
                DispatchConfig base = testConfig("a-very-strong-random-test-secret-key-32+bytes").dispatch();
                return new DispatchConfig() {
                    @Override public int offerTtlSeconds() { return base.offerTtlSeconds(); }
                    @Override public int riderOfflineSeconds() { return base.riderOfflineSeconds(); }
                    @Override public List<Double> radiiKm() { return base.radiiKm(); }
                    @Override public double avgSpeedKmh() { return base.avgSpeedKmh(); }
                    @Override public double roadFactor() { return base.roadFactor(); }
                    @Override public int maxAttempts() { return base.maxAttempts(); }
                    @Override public long prepDelayThresholdSeconds() { return base.prepDelayThresholdSeconds(); }
                    @Override public long dispatchDelayThresholdSeconds() { return base.dispatchDelayThresholdSeconds(); }
                    @Override public long pickupDelayThresholdSeconds() { return base.pickupDelayThresholdSeconds(); }
                    @Override public long riderStallThresholdSeconds() { return base.riderStallThresholdSeconds(); }
                    @Override public double transitDelayMultiplier() { return base.transitDelayMultiplier(); }
                    @Override public boolean workerEnabled() { return true; }
                    @Override public int workerConcurrency() { return base.workerConcurrency(); }
                    @Override public long streamMaxLen() { return base.streamMaxLen(); }
                    @Override public long dlqMaxLen() { return base.dlqMaxLen(); }
                    @Override public int maxCandidatesPerRadius() { return base.maxCandidatesPerRadius(); }
                    @Override public int triedTtlSeconds() { return base.triedTtlSeconds(); }
                    @Override public int reconcileStuckAfterSeconds() { return 20; }
                    @Override public int reconcileBatchSize() { return 1; }
                    @Override public int reconcileCooldownSeconds() { return 60; }
                    @Override public int reconcileMaxAgeSeconds() { return 1800; }
                    @Override public boolean hygieneEnabled() { return true; }
                    @Override public int hygieneSoftThresholdPercent() { return 70; }
                    @Override public int hygieneHardThresholdPercent() { return 85; }
                    @Override public int hygieneMaxScanKeys() { return 1000; }
                    @Override public int riderMetaTtlSeconds() { return 3600; }
                    @Override public int idempotencyTtlSeconds() { return 3600; }
                    @Override public int assignedTtlSeconds() { return 3600; }
                };
            }
        };

        DispatchWorkerService worker = new DispatchWorkerService() {
            @Override
            List<ExpiredOfferRef> persistStaleExpiredOffers(Instant ts, int limit) {
                return List.of();
            }

            @Override
            List<StuckOrderRef> loadStuckReadyOrders(Instant readyAfter, Instant readyBefore, Instant ts, int limit) {
                seenAfter.add(readyAfter);
                if (seenAfter.size() == 1) {
                    return List.of(new StuckOrderRef(order1, firstReadyAt));
                }
                if (seenAfter.size() == 2) {
                    return List.of(new StuckOrderRef(order2, now.minusSeconds(60)));
                }
                return List.of(new StuckOrderRef(order1, firstReadyAt));
            }
        };
        worker.config = smallBatchConfig;
        worker.redis = state.dataSource();
        worker.queueService = queue;

        // Tick 1: starts at minReadyAt (now - 1800s), enqueues order1, advances cursor to firstReadyAt.
        worker.reconcileOnce(now);
        assertEquals(now.minusSeconds(1800), seenAfter.get(0));
        // Tick 2: starts at firstReadyAt (no starvation!), enqueues order2.
        worker.reconcileOnce(now);
        assertEquals(firstReadyAt, seenAfter.get(1));
        // Tick 3: order1 is still on cooldown so it is NOT re-enqueued a second time.
        worker.reconcileOnce(now);
        assertEquals(List.of(order1, order2), queue.enqueued);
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

    @Test
    @SuppressWarnings("unchecked")
    void processMessageAcksAndDropsMissingOrMalformedOrderId() {
        List<String> acked = new ArrayList<>();
        StreamCommands<String, String, String> streamCmds = (StreamCommands<String, String, String>) Proxy.newProxyInstance(
                StreamCommands.class.getClassLoader(),
                new Class<?>[]{StreamCommands.class},
                (p, m, args) -> {
                    if ("xack".equals(m.getName())) {
                        acked.add(args[2] instanceof String[] arr ? arr[0] : (String) args[2]);
                        return 1;
                    }
                    return null;
                }
        );
        DispatchWorkerService worker = new DispatchWorkerService();
        worker.running.set(true);
        worker.redis = (RedisDataSource) Proxy.newProxyInstance(
                RedisDataSource.class.getClassLoader(),
                new Class<?>[]{RedisDataSource.class},
                (p, m, args) -> "stream".equals(m.getName()) ? streamCmds : null
        );
        worker.attemptService = new DispatchAttemptService() {
            @Override
            public void dispatchOrder(UUID orderId, int attempt) {
                throw new AssertionError("Should never dispatch malformed order_id");
            }
        };

        worker.processMessage(new StreamMessage<>(RedisKeys.DISPATCH_STREAM, "1-0", Map.of()));
        worker.processMessage(new StreamMessage<>(RedisKeys.DISPATCH_STREAM, "2-0", Map.of("order_id", "not-a-uuid")));
        assertEquals(List.of("1-0", "2-0"), acked);
    }

    @Test
    @SuppressWarnings("unchecked")
    void processMessageSchedulesRetryBelowMaxAttemptsAndDlqAtMaxAttempts() {
        List<String> retries = new ArrayList<>();
        List<String> dlqs = new ArrayList<>();
        List<String> acked = new ArrayList<>();
        UUID orderId = UUID.randomUUID();

        StreamCommands<String, String, String> streamCmds = (StreamCommands<String, String, String>) Proxy.newProxyInstance(
                StreamCommands.class.getClassLoader(),
                new Class<?>[]{StreamCommands.class},
                (p, m, args) -> {
                    if ("xack".equals(m.getName())) {
                        acked.add(args[2] instanceof String[] arr ? arr[0] : (String) args[2]);
                        return 1;
                    }
                    return null;
                }
        );

        DispatchWorkerService worker = new DispatchWorkerService();
        worker.running.set(true);
        worker.config = testConfig("a-very-strong-random-test-secret-key-32+bytes");
        worker.redis = (RedisDataSource) Proxy.newProxyInstance(
                RedisDataSource.class.getClassLoader(),
                new Class<?>[]{RedisDataSource.class},
                (p, m, args) -> "stream".equals(m.getName()) ? streamCmds : null
        );
        worker.attemptService = new DispatchAttemptService() {
            @Override
            public void dispatchOrder(UUID oid, int attempt) {
                throw new RuntimeException("transient failure");
            }
        };
        worker.queueService = new RecordingQueueService() {
            @Override
            public void scheduleRetry(UUID oid, int nextAttempt, long runAtMs) {
                retries.add(oid + ":" + nextAttempt);
            }
            @Override
            public void sendToDlq(UUID oid, int attempt, String reason) {
                dlqs.add(oid + ":" + attempt);
            }
        };

        worker.processMessage(new StreamMessage<>(RedisKeys.DISPATCH_STREAM, "10-0", Map.of("order_id", orderId.toString(), "attempt", "3")));
        worker.processMessage(new StreamMessage<>(RedisKeys.DISPATCH_STREAM, "11-0", Map.of("order_id", orderId.toString(), "attempt", "10")));

        assertEquals(List.of(orderId + ":4"), retries);
        assertEquals(List.of(orderId + ":10"), dlqs);
        assertEquals(List.of("10-0", "11-0"), acked);
    }

    @Test
    void expireDueOffersIgnoresMalformedMembersAndEmptySweep() {
        FakeRedisState state = new FakeRedisState();
        state.deadlines.add("bad-member");
        state.deadlines.add("not-uuid:not-uuid:not-uuid");
        RecordingQueueService queue = new RecordingQueueService();

        DispatchWorkerService worker = new DispatchWorkerService() {
            @Override
            int persistExpiredOffers(List<UUID> offerIds, Instant now) {
                throw new AssertionError("Should not hit DB for malformed deadlines");
            }
        };
        worker.config = testConfig("a-very-strong-random-test-secret-key-32+bytes");
        worker.redis = state.dataSource();
        worker.queueService = queue;

        worker.expireDueOffers(System.currentTimeMillis());
        assertTrue(state.deadlines.isEmpty());
        assertTrue(queue.enqueued.isEmpty());
    }
}
