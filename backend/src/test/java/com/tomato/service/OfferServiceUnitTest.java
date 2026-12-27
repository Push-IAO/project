package com.tomato.service;

import com.tomato.advice.ApiException;
import com.tomato.config.RedisKeys;
import com.tomato.dtos.OrderDtos.OrderTrackingEvent;
import com.tomato.dtos.RiderDtos.LiveRiderMeta;
import com.tomato.entities.DispatchOfferEntity;
import com.tomato.entities.OfferStatus;
import com.tomato.entities.OrderStatus;
import com.tomato.repositories.DispatchOfferRepository;
import com.tomato.repositories.DispatchOfferRepository.OfferRiderRef;
import com.tomato.repositories.DispatchOfferRepository.PendingOfferMeta;
import com.tomato.repositories.OrderRepository;
import com.tomato.repositories.OrderRepository.OrderDispatchSummary;
import com.tomato.repositories.RiderRepository;
import com.tomato.repositories.RiderRepository.RiderCapacityView;
import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.redis.datasource.keys.KeyCommands;
import io.quarkus.redis.datasource.set.SetCommands;
import io.quarkus.redis.datasource.sortedset.SortedSetCommands;
import io.vertx.redis.client.Response;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OfferServiceUnitTest {

    @SuppressWarnings("unchecked")
    private static RedisDataSource fakeRedis(long pendingCount, boolean throwOnScard, Set<String> deletedKeys, Set<String> sremCalls, Set<String> zremCalls) {
        SetCommands<String, String> setCmds = (SetCommands<String, String>) Proxy.newProxyInstance(
                SetCommands.class.getClassLoader(),
                new Class<?>[]{SetCommands.class},
                (p, m, args) -> switch (m.getName()) {
                    case "scard" -> {
                        if (throwOnScard) throw new RuntimeException("redis down");
                        yield pendingCount;
                    }
                    case "srem" -> {
                        sremCalls.add(args[0] + ":" + (args[1] instanceof String[] a ? String.join(",", a) : args[1]));
                        yield 1;
                    }
                    default -> null;
                }
        );
        KeyCommands<String> keyCmds = (KeyCommands<String>) Proxy.newProxyInstance(
                KeyCommands.class.getClassLoader(),
                new Class<?>[]{KeyCommands.class},
                (p, m, args) -> {
                    if ("del".equals(m.getName())) {
                        deletedKeys.add(args[0] instanceof String[] a ? a[0] : (String) args[0]);
                        return 1;
                    }
                    return null;
                }
        );
        SortedSetCommands<String, String> zsetCmds = (SortedSetCommands<String, String>) Proxy.newProxyInstance(
                SortedSetCommands.class.getClassLoader(),
                new Class<?>[]{SortedSetCommands.class},
                (p, m, args) -> {
                    if ("zrem".equals(m.getName())) {
                        zremCalls.add((String) args[0]);
                        return 1;
                    }
                    return null;
                }
        );
        return (RedisDataSource) Proxy.newProxyInstance(
                RedisDataSource.class.getClassLoader(),
                new Class<?>[]{RedisDataSource.class},
                (p, m, args) -> switch (m.getName()) {
                    case "set" -> setCmds;
                    case "key" -> keyCmds;
                    case "sortedSet" -> zsetCmds;
                    default -> null;
                }
        );
    }

    @Test
    void getActiveOffersUsesZeroDbFastPathWhenRedisPendingSetEmpty() {
        int[] dbCalls = {0};
        OfferService svc = new OfferService();
        svc.redis = fakeRedis(0L, false, new HashSet<>(), new HashSet<>(), new HashSet<>());
        svc.offerRepository = new DispatchOfferRepository() {
            @Override
            public List<DispatchOfferEntity> findActiveOffersForRider(UUID riderId, Instant now) {
                dbCalls[0]++;
                return List.of();
            }
        };

        var resp = svc.getActiveOffers(UUID.randomUUID());
        assertTrue(resp.offers().isEmpty());
        assertEquals(0, dbCalls[0]);
    }

    @Test
    void getActiveOffersFallsBackToDbWhenRedisThrows() {
        UUID riderId = UUID.randomUUID();
        UUID offerId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        DispatchOfferEntity entity = new DispatchOfferEntity();
        entity.id = offerId;
        entity.orderId = orderId;
        entity.status = OfferStatus.PENDING;
        entity.distanceKm = 1.2;
        entity.expiresAt = Instant.now().plusSeconds(20);
        entity.surgeMultiplier = BigDecimal.ONE;

        OfferService svc = new OfferService();
        svc.redis = fakeRedis(0L, true, new HashSet<>(), new HashSet<>(), new HashSet<>());
        svc.offerRepository = new DispatchOfferRepository() {
            @Override
            public List<DispatchOfferEntity> findActiveOffersForRider(UUID rid, Instant now) {
                return List.of(entity);
            }
        };

        var resp = svc.getActiveOffers(riderId);
        assertEquals(1, resp.offers().size());
        assertEquals(offerId, resp.offers().get(0).offer_id());
    }

    @Test
    void acceptOfferReturns409WhenExpiredOrMissing() {
        OfferService svc = new OfferService();
        svc.offerRepository = new DispatchOfferRepository() {
            @Override
            public Optional<PendingOfferMeta> findPendingOfferMetaForRider(UUID offerId, UUID riderId, Instant now) {
                return Optional.empty();
            }
        };

        ApiException ex = assertThrows(ApiException.class, () -> svc.acceptOffer(UUID.randomUUID(), UUID.randomUUID()));
        assertEquals(409, ex.getStatus());
        assertEquals("OFFER_UNAVAILABLE", ex.getCode());
    }

    @Test
    void acceptOfferReturns409WhenOrderAlreadyAssigned() {
        UUID orderId = UUID.randomUUID();
        OfferService svc = new OfferService();
        svc.offerRepository = new DispatchOfferRepository() {
            @Override
            public Optional<PendingOfferMeta> findPendingOfferMetaForRider(UUID offerId, UUID riderId, Instant now) {
                return Optional.of(new PendingOfferMeta(orderId, null, 0.0, BigDecimal.ONE));
            }
        };
        svc.orderRepository = new OrderRepository() {
            @Override
            public boolean atomicAssignRider(UUID oid, UUID rid, UUID batchGroupId, BigDecimal surge, Instant now) {
                return false;
            }
        };

        ApiException ex = assertThrows(ApiException.class, () -> svc.acceptOffer(UUID.randomUUID(), UUID.randomUUID()));
        assertEquals(409, ex.getStatus());
        assertEquals("ORDER_ALREADY_ASSIGNED", ex.getCode());
    }

    @Test
    void acceptOfferReturns409WhenRiderAtCapacity() {
        UUID orderId = UUID.randomUUID();
        OfferService svc = new OfferService();
        svc.offerRepository = new DispatchOfferRepository() {
            @Override
            public Optional<PendingOfferMeta> findPendingOfferMetaForRider(UUID offerId, UUID riderId, Instant now) {
                return Optional.of(new PendingOfferMeta(orderId, null, 0.0, BigDecimal.ONE));
            }
        };
        svc.orderRepository = new OrderRepository() {
            @Override
            public boolean atomicAssignRider(UUID oid, UUID rid, UUID batchGroupId, BigDecimal surge, Instant now) {
                return true;
            }
        };
        svc.riderRepository = new RiderRepository() {
            @Override
            public boolean atomicIncrementActiveOrders(UUID riderId) {
                return false;
            }
        };

        ApiException ex = assertThrows(ApiException.class, () -> svc.acceptOffer(UUID.randomUUID(), UUID.randomUUID()));
        assertEquals(409, ex.getStatus());
        assertEquals("RIDER_AT_CAPACITY", ex.getCode());
    }

    @Test
    void acceptOfferHappyPathSyncsRedisCancelsSiblingsAndPublishesEvent() {
        UUID riderId = UUID.randomUUID();
        UUID siblingRider = UUID.randomUUID();
        UUID offerId = UUID.randomUUID();
        UUID siblingOffer = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        UUID batchGroup = UUID.randomUUID();
        Set<String> sremCalls = new HashSet<>();
        int[] batchPropCalls = {0};
        List<OrderTrackingEvent> published = new ArrayList<>();
        int[] luaCalls = {0};

        OfferService svc = new OfferService();
        svc.config = DelayClassifierServiceTest.stubConfig();
        svc.redis = fakeRedis(1L, false, new HashSet<>(), sremCalls, new HashSet<>());
        svc.lua = new RedisLuaExecutor() {
            @Override
            public Response eval(String script, List<String> keys, List<String> args) {
                luaCalls[0]++;
                return null;
            }
        };
        svc.offerRepository = new DispatchOfferRepository() {
            @Override
            public Optional<PendingOfferMeta> findPendingOfferMetaForRider(UUID oid, UUID rid, Instant now) {
                return Optional.of(new PendingOfferMeta(orderId, batchGroup, 0.8, new BigDecimal("1.50")));
            }
            @Override
            public Optional<UUID> atomicAcceptOffer(UUID oid, UUID rid, Instant now) {
                return Optional.of(orderId);
            }
            @Override
            public List<OfferRiderRef> cancelOtherPendingOffersReturningRefs(UUID oid, UUID acceptedId, Instant now) {
                return List.of(new OfferRiderRef(siblingOffer, siblingRider));
            }
        };
        svc.orderRepository = new OrderRepository() {
            @Override
            public boolean atomicAssignRider(UUID oid, UUID rid, UUID bg, BigDecimal surge, Instant now) {
                return true;
            }
            @Override
            public int assignBatchGroupToRiderActiveOrders(UUID rid, UUID bg) {
                batchPropCalls[0]++;
                return 1;
            }
            @Override
            public Optional<OrderDispatchSummary> findDispatchSummary(UUID oid) {
                return Optional.of(new OrderDispatchSummary(orderId, OrderStatus.READY, riderId, 12.97, 77.59, 12.99, 77.61));
            }
        };
        svc.riderRepository = new RiderRepository() {
            @Override
            public boolean atomicIncrementActiveOrders(UUID rid) {
                return true;
            }
            @Override
            public Optional<RiderCapacityView> findCapacityView(UUID rid) {
                return Optional.of(new RiderCapacityView(rid, 2, 1, true));
            }
        };
        svc.locationService = new RiderLocationService() {
            @Override
            public void cacheActiveOrderCoords(UUID rid, UUID oid, OrderStatus st, double pLat, double pLng, double dLat, double dLng) {
            }
            @Override
            public Optional<LiveRiderMeta> getLiveMeta(UUID rid) {
                return Optional.of(new LiveRiderMeta(riderId, 12.96, 77.58, System.currentTimeMillis(), true, 2, 1));
            }
        };
        svc.surgeService = new SurgeService() {
            @Override
            public void clearReadyDemand(UUID oid, double lat, double lng) {
            }
        };
        svc.trackingHub = new TrackingHubService() {
            @Override
            public void publish(OrderTrackingEvent event) {
                published.add(event);
            }
        };

        var resp = svc.acceptOffer(riderId, offerId);
        assertEquals("ACCEPTED", resp.status());
        assertEquals(batchGroup, resp.batch_group_id());
        assertEquals(1, batchPropCalls[0]);
        assertEquals(1, luaCalls[0]);
        assertEquals(1, published.size());
        assertTrue(sremCalls.contains(RedisKeys.riderPendingOffers(riderId) + ":" + offerId));
        assertTrue(sremCalls.contains(RedisKeys.riderPendingOffers(siblingRider) + ":" + siblingOffer));
    }

    @Test
    void declineOfferCleansRedisAndRequeuesOrderOrThrows409() {
        UUID riderId = UUID.randomUUID();
        UUID offerId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        Set<String> deleted = new HashSet<>();
        Set<String> srem = new HashSet<>();
        Set<String> zrem = new HashSet<>();
        List<UUID> requeued = new ArrayList<>();

        OfferService svc = new OfferService();
        svc.redis = fakeRedis(1L, false, deleted, srem, zrem);
        svc.queueService = new DispatchQueueService() {
            @Override
            public void enqueueOrder(UUID oid, int attempt) {
                requeued.add(oid);
            }
        };
        svc.offerRepository = new DispatchOfferRepository() {
            @Override
            public Optional<UUID> atomicDeclineOffer(UUID oid, UUID rid, Instant now) {
                return Optional.empty();
            }
        };
        ApiException ex = assertThrows(ApiException.class, () -> svc.declineOffer(riderId, offerId));
        assertEquals("OFFER_UNAVAILABLE", ex.getCode());

        svc.offerRepository = new DispatchOfferRepository() {
            @Override
            public Optional<UUID> atomicDeclineOffer(UUID oid, UUID rid, Instant now) {
                return Optional.of(orderId);
            }
        };
        var resp = svc.declineOffer(riderId, offerId);
        assertEquals(OfferStatus.DECLINED, resp.status());
        assertEquals(List.of(orderId), requeued);
        assertTrue(deleted.contains(RedisKeys.dispatchOffer(offerId)));
        assertTrue(zrem.contains(RedisKeys.DISPATCH_OFFER_DEADLINES));
    }
}
