package com.tomato.live;

import com.tomato.config.RedisKeys;
import com.tomato.repositories.DispatchOfferRepository;
import com.tomato.repositories.OrderRepository;
import com.tomato.service.DispatchAttemptService;
import com.tomato.service.RiderLocationService;
import com.tomato.utils.UuidV7;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * G1: Dedicated live concurrency & dispatch race integration tests running against
 * real Neon PostgreSQL (test branch) and Docker Redis 8.
 */
@Tag("live")
@QuarkusTest
@TestProfile(LiveIntegrationTestProfile.class)
class LiveDispatchRaceIntegrationTest {

    @Inject
    RedisDataSource redis;

    @Inject
    DispatchAttemptService dispatchAttemptService;

    @Inject
    RiderLocationService locationService;

    @Inject
    OrderRepository orderRepository;

    @Inject
    DispatchOfferRepository offerRepository;

    @Inject
    EntityManager em;

    @Test
    void v3PreventsDuplicatePendingOffersAndEightWayAssignProducesOneWinner() throws Exception {
        Response actors = provisionActors(8, 1, 1, 2, 12.9716, 77.5946);
        List<String> riderIds = actors.path("riders.id");
        String restId = actors.path("restaurants[0].id");
        String custToken = actors.path("customers[0].token");

        UUID orderId = createReadyOrder(custToken, restId);
        // V3 enforces at most one live PENDING offer per order (even for different riders).
        UUID firstOffer = seedSinglePendingOffer(orderId, UUID.fromString(riderIds.get(0)));
        assertNotNull(firstOffer);
        boolean secondInserted = QuarkusTransaction.requiringNew().call(() -> {
            com.tomato.entities.DispatchOfferEntity dup = new com.tomato.entities.DispatchOfferEntity();
            dup.id = UuidV7.next();
            dup.orderId = orderId;
            dup.riderId = UUID.fromString(riderIds.get(1));
            dup.distanceKm = 0.4;
            dup.expiresAt = java.time.Instant.now().plusSeconds(30);
            dup.createdAt = java.time.Instant.now();
            return offerRepository.insertPendingOfferIfAbsent(dup);
        });
        assertTrue(!secondInserted, "V3 unique index must block a second PENDING offer for the same order");
        assertEquals(1L, countOffersByStatus(orderId, "PENDING"));

        // Eight competing riders racing atomicAssignRider on the same order -> strictly 1 winner, 0 deadlocks.
        CountDownLatch ready = new CountDownLatch(8);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger wins = new AtomicInteger();
        AtomicInteger losses = new AtomicInteger();
        AtomicInteger unexpected = new AtomicInteger();

        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            final UUID riderUuid = UUID.fromString(riderIds.get(i));
            futures.add(pool.submit(() -> {
                ready.countDown();
                try {
                    go.await();
                    boolean won = QuarkusTransaction.requiringNew()
                            .call(() -> orderRepository.atomicAssignRider(orderId, riderUuid, java.time.Instant.now()));
                    if (won) {
                        wins.incrementAndGet();
                    } else {
                        losses.incrementAndGet();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (Exception e) {
                    unexpected.incrementAndGet();
                }
            }));
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        go.countDown();
        for (Future<?> f : futures) {
            f.get(15, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        assertEquals(1, wins.get(), "Exactly 1 rider must win the order");
        assertEquals(7, losses.get(), "All 7 losing riders must fail conditional update");
        assertEquals(0, unexpected.get(), "Zero 500s or deadlocks allowed");
    }

    @Test
    void pendingOffersCountTowardRiderCapacityAndBlockThirdOffer() {
        Response actors = provisionActors(1, 1, 1, 2, 13.3000, 77.8000);
        String riderId = actors.path("riders[0].id");
        String riderToken = actors.path("riders[0].token");
        UUID riderUuid = UUID.fromString(riderId);
        String restId = actors.path("restaurants[0].id");
        String custToken = actors.path("customers[0].token");

        given().header("Authorization", "Bearer " + riderToken)
                .contentType(ContentType.JSON)
                .body(Map.of("lat", 13.3000, "lng", 77.8000))
                .when().post("/api/riders/" + riderId + "/location")
                .then().statusCode(200);

        UUID o1 = createReadyOrder(custToken, restId);
        UUID o2 = createReadyOrder(custToken, restId);
        UUID o3 = createReadyOrder(custToken, restId);

        dispatchAttemptService.dispatchOrder(o1, 1);
        dispatchAttemptService.dispatchOrder(o2, 1);
        dispatchAttemptService.dispatchOrder(o3, 1);

        assertEquals(1L, countOffersByStatus(o1, "PENDING"), "Order 1 should be offered");
        assertEquals(1L, countOffersByStatus(o2, "PENDING"), "Order 2 should be offered");
        assertEquals(0L, countOffersByStatus(o3, "PENDING"), "Rider with cap=2 already holding 2 pending offers must NOT receive a 3rd");
    }

    @Test
    void concurrentDuplicateCreateOrdersReturnSameOrderId() throws Exception {
        Response actors = provisionActors(0, 1, 1, 2, 12.9716, 77.5946);
        String restId = actors.path("restaurants[0].id");
        String custToken = actors.path("customers[0].token");
        String idemKey = "dup-race-" + UUID.randomUUID();
        Map<String, Object> body = Map.of(
                "restaurant_id", restId,
                "dropoff_lat", 12.99,
                "dropoff_lng", 77.61,
                "items", List.of(Map.of("name", "Taco", "quantity", 2, "unit_price", 8.50))
        );

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Future<Response>> futures = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                return given()
                        .header("Authorization", "Bearer " + custToken)
                        .header("Idempotency-Key", idemKey)
                        .contentType(ContentType.JSON)
                        .body(body)
                        .when().post("/api/orders")
                        .then().extract().response();
            }));
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        go.countDown();
        Response r1 = futures.get(0).get(15, TimeUnit.SECONDS);
        Response r2 = futures.get(1).get(15, TimeUnit.SECONDS);
        pool.shutdownNow();

        assertTrue(r1.statusCode() == 200 || r1.statusCode() == 201, "Expected 200/201, got " + r1.statusCode() + " " + r1.asString());
        assertTrue(r2.statusCode() == 200 || r2.statusCode() == 201, "Expected 200/201, got " + r2.statusCode() + " " + r2.asString());
        assertEquals((String) r1.path("id"), (String) r2.path("id"), "Both concurrent calls must return the same order");
    }

    @Test
    void oneRiderCapacityTwoRacingSixOrdersNeverExceedsCapacity() throws Exception {
        Response actors = provisionActors(1, 1, 1, 2, 12.9716, 77.5946);
        String riderId = actors.path("riders[0].id");
        String riderToken = actors.path("riders[0].token");
        UUID riderUuid = UUID.fromString(riderId);
        String restId = actors.path("restaurants[0].id");
        String custToken = actors.path("customers[0].token");

        List<UUID> orderIds = new ArrayList<>();
        List<UUID> offerIds = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            UUID oid = createReadyOrder(custToken, restId);
            orderIds.add(oid);
            offerIds.add(seedSinglePendingOffer(oid, riderUuid));
        }

        CountDownLatch ready = new CountDownLatch(6);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger wins = new AtomicInteger();
        AtomicInteger atCapacity = new AtomicInteger();
        AtomicInteger unexpected = new AtomicInteger();

        ExecutorService pool = Executors.newFixedThreadPool(6);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            final int idx = i;
            futures.add(pool.submit(() -> {
                ready.countDown();
                try {
                    go.await();
                    Response r = given()
                            .header("Authorization", "Bearer " + riderToken)
                            .when().post("/api/riders/" + riderId + "/offers/" + offerIds.get(idx) + "/accept")
                            .then().extract().response();
                    if (r.statusCode() == 200) {
                        wins.incrementAndGet();
                    } else if (r.statusCode() == 409 && "RIDER_AT_CAPACITY".equals(r.path("code"))) {
                        atCapacity.incrementAndGet();
                    } else {
                        unexpected.incrementAndGet();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        go.countDown();
        for (Future<?> f : futures) {
            f.get(15, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        assertEquals(2, wins.get(), "Rider with capacity=2 must accept at most 2 orders");
        assertEquals(4, atCapacity.get(), "Remaining 4 accepts must fail with 409 RIDER_AT_CAPACITY");
        assertEquals(0, unexpected.get(), "Zero 500s or deadlocks allowed");
        assertEquals(2, riderActiveOrders(riderUuid));

        Long assignedCount = em.createQuery("SELECT COUNT(o) FROM OrderEntity o WHERE o.riderId = :rid", Long.class)
                .setParameter("rid", riderUuid).getSingleResult();
        assertEquals(2L, assignedCount);
    }

    @Test
    void parallelDispatchWorkersNeverCreateDuplicatePendingOffers() throws Exception {
        // Use isolated coordinates (13.2000, 77.7000) so riders from other tests do not interfere.
        Response actors = provisionActors(3, 1, 1, 2, 13.2000, 77.7000);
        List<String> riderIds = actors.path("riders.id");
        List<String> riderTokens = actors.path("riders.token");
        String restId = actors.path("restaurants[0].id");
        String custToken = actors.path("customers[0].token");

        for (int i = 0; i < 3; i++) {
            given().header("Authorization", "Bearer " + riderTokens.get(i))
                    .contentType(ContentType.JSON)
                    .body(Map.of("lat", 13.2000 + (i * 0.001), "lng", 77.7000))
                    .when().post("/api/riders/" + riderIds.get(i) + "/location")
                    .then().statusCode(200);
        }

        UUID orderId = createReadyOrder(custToken, restId);

        CountDownLatch ready = new CountDownLatch(5);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger errors = new AtomicInteger();

        ExecutorService pool = Executors.newFixedThreadPool(5);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                try {
                    go.await();
                    dispatchAttemptService.dispatchOrder(orderId, 1);
                } catch (Exception e) {
                    errors.incrementAndGet();
                }
            }));
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        go.countDown();
        for (Future<?> f : futures) {
            f.get(15, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        assertEquals(0, errors.get(), "Parallel dispatch attempts must not throw");

        Long totalPending = ((Number) em.createNativeQuery("""
                        SELECT COUNT(*) FROM dispatch_offers WHERE order_id = :oid AND status = 'PENDING'
                        """, Long.class)
                .setParameter("oid", orderId)
                .getSingleResult()).longValue();
        assertEquals(1L, totalPending, "V3 guarantees strictly 1 live PENDING offer per order even under parallel dispatch");
    }

    @Test
    void sameRiderDuplicateAcceptRetriesIncrementActiveOrdersOnlyOnce() throws Exception {
        Response actors = provisionActors(1, 1, 1, 2, 12.9716, 77.5946);
        String riderId = actors.path("riders[0].id");
        String riderToken = actors.path("riders[0].token");
        UUID riderUuid = UUID.fromString(riderId);
        String restId = actors.path("restaurants[0].id");
        String custToken = actors.path("customers[0].token");

        UUID orderId = createReadyOrder(custToken, restId);
        UUID offerId = seedSinglePendingOffer(orderId, riderUuid);

        CountDownLatch ready = new CountDownLatch(4);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger wins = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();
        AtomicInteger unexpected = new AtomicInteger();

        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                try {
                    go.await();
                    int code = given()
                            .header("Authorization", "Bearer " + riderToken)
                            .when().post("/api/riders/" + riderId + "/offers/" + offerId + "/accept")
                            .then().extract().statusCode();
                    if (code == 200) {
                        wins.incrementAndGet();
                    } else if (code == 409) {
                        conflicts.incrementAndGet();
                    } else {
                        unexpected.incrementAndGet();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        go.countDown();
        for (Future<?> f : futures) {
            f.get(15, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        assertEquals(1, wins.get());
        assertEquals(3, conflicts.get());
        assertEquals(0, unexpected.get());
        assertEquals(1, riderActiveOrders(riderUuid));
    }

    @Test
    void acceptVsCancelRaceLeavesDatabaseConsistent() throws Exception {
        Response actors = provisionActors(1, 1, 1, 2, 12.9716, 77.5946);
        String riderId = actors.path("riders[0].id");
        String riderToken = actors.path("riders[0].token");
        UUID riderUuid = UUID.fromString(riderId);
        String restId = actors.path("restaurants[0].id");
        String restToken = actors.path("restaurants[0].token");
        String custToken = actors.path("customers[0].token");

        UUID orderId = createReadyOrder(custToken, restId);
        UUID offerId = seedSinglePendingOffer(orderId, riderUuid);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger acceptStatus = new AtomicInteger();
        AtomicInteger cancelStatus = new AtomicInteger();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<?> acceptTask = pool.submit(() -> {
            ready.countDown();
            try {
                go.await();
                acceptStatus.set(given()
                        .header("Authorization", "Bearer " + riderToken)
                        .when().post("/api/riders/" + riderId + "/offers/" + offerId + "/accept")
                        .then().extract().statusCode());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        Future<?> cancelTask = pool.submit(() -> {
            ready.countDown();
            try {
                go.await();
                cancelStatus.set(given()
                        .header("Authorization", "Bearer " + restToken)
                        .contentType(ContentType.JSON)
                        .body(Map.of("status", "CANCELLED", "reason", "Race cancel"))
                        .when().post("/api/orders/" + orderId + "/status")
                        .then().extract().statusCode());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        assertTrue(ready.await(5, TimeUnit.SECONDS));
        go.countDown();
        acceptTask.get(15, TimeUnit.SECONDS);
        cancelTask.get(15, TimeUnit.SECONDS);
        pool.shutdownNow();

        assertTrue(acceptStatus.get() == 200 || acceptStatus.get() == 409,
                "Accept must either succeed cleanly before cancel or return 409, got " + acceptStatus.get());
        assertTrue(cancelStatus.get() == 200 || cancelStatus.get() == 409,
                "Cancel must return 200 or 409 optimistic-lock conflict if accept bumped version, got " + cancelStatus.get());

        // If cancel lost the @Version optimistic-lock race, retrying cancel must succeed and clean up rider slot.
        if (cancelStatus.get() == 409) {
            given().header("Authorization", "Bearer " + restToken)
                    .contentType(ContentType.JSON)
                    .body(Map.of("status", "CANCELLED", "reason", "Race cancel retry"))
                    .when().post("/api/orders/" + orderId + "/status")
                    .then().statusCode(200);
        }

        assertEquals(0L, countOffersByStatus(orderId, "PENDING"), "No PENDING offers may remain after cancel");
        assertEquals(0, riderActiveOrders(riderUuid), "Rider active_orders must be 0 after cancel settles");
    }

    @Test
    void freshPingRacingWithOfflineSweepKeepsRiderOnline() throws Exception {
        Response actors = provisionActors(1, 0, 0, 2, 12.9716, 77.5946);
        String riderId = actors.path("riders[0].id");
        String riderToken = actors.path("riders[0].token");
        UUID riderUuid = UUID.fromString(riderId);

        // Seed rider as online, then run ping + offline sweep together.
        given().header("Authorization", "Bearer " + riderToken)
                .contentType(ContentType.JSON)
                .body(Map.of("lat", 12.9716, "lng", 77.5946))
                .when().post("/api/riders/" + riderId + "/location")
                .then().statusCode(200);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<?> pingTask = pool.submit(() -> {
            ready.countDown();
            try {
                go.await();
                for (int i = 0; i < 3; i++) {
                    given().header("Authorization", "Bearer " + riderToken)
                            .contentType(ContentType.JSON)
                            .body(Map.of("lat", 12.9716 + (i * 0.0005), "lng", 77.5946))
                            .when().post("/api/riders/" + riderId + "/location")
                            .then().statusCode(200);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        Future<?> sweepTask = pool.submit(() -> {
            ready.countDown();
            try {
                go.await();
                for (int i = 0; i < 3; i++) {
                    locationService.sweepOfflineRiders();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        assertTrue(ready.await(5, TimeUnit.SECONDS));
        go.countDown();
        pingTask.get(15, TimeUnit.SECONDS);
        sweepTask.get(15, TimeUnit.SECONDS);
        pool.shutdownNow();

        assertEquals("1", redis.hash(String.class).hget(RedisKeys.riderMeta(riderUuid), "online"));
        assertNotNull(redis.sortedSet(String.class).zscore(RedisKeys.RIDERS_HEARTBEAT, riderId));
    }

    private Response provisionActors(int riders, int restaurants, int customers, int cap, double lat, double lng) {
        return given().contentType(ContentType.JSON)
                .body(Map.of("riders", riders, "restaurants", restaurants, "customers", customers,
                        "near", Map.of("lat", lat, "lng", lng), "rider_capacity", cap))
                .when().post("/api/eval/actors")
                .then().statusCode(200).extract().response();
    }

    private UUID createReadyOrder(String custTok, String restId) {
        String oid = given().header("Authorization", "Bearer " + custTok)
                .header("Idempotency-Key", "race-" + UUID.randomUUID()).contentType(ContentType.JSON)
                .body(Map.of("restaurant_id", restId, "dropoff_lat", 12.99, "dropoff_lng", 77.61,
                        "items", List.of(Map.of("name", "Dish", "quantity", 1, "unit_price", 12.00))))
                .when().post("/api/orders")
                .then().statusCode(201).extract().path("id");
        UUID uuid = UUID.fromString(oid);
        markPaidAndReady(uuid);
        return uuid;
    }

    @Transactional
    void markPaidAndReady(UUID orderId) {
        em.createNativeStatement("UPDATE orders SET payment_status = 'SUCCEEDED', status = 'READY', paid_at = NOW(), accepted_at = NOW(), ready_at = NOW() WHERE id = :oid")
                .setParameter("oid", orderId).execute();
    }

    @Transactional
    List<UUID> seedPendingOffersForOrder(UUID orderId, List<UUID> riderIds) {
        List<UUID> offerIds = new ArrayList<>(riderIds.size());
        for (UUID rid : riderIds) {
            offerIds.add(insertPendingOffer(orderId, rid));
        }
        return offerIds;
    }

    @Transactional
    UUID seedSinglePendingOffer(UUID orderId, UUID riderId) {
        return insertPendingOffer(orderId, riderId);
    }

    private UUID insertPendingOffer(UUID orderId, UUID riderId) {
        UUID offerId = UuidV7.next();
        em.createNativeStatement("""
                        INSERT INTO dispatch_offers (id, order_id, rider_id, status, distance_km, expires_at, created_at)
                        VALUES (:id, :orderId, :riderId, 'PENDING', 0.4, NOW() + INTERVAL '30 seconds', NOW())
                        """)
                .setParameter("id", offerId)
                .setParameter("orderId", orderId)
                .setParameter("riderId", riderId)
                .execute();
        return offerId;
    }

    private long countOffersByStatus(UUID orderId, String status) {
        return em.createNativeQuery("SELECT COUNT(*) FROM dispatch_offers WHERE order_id = :oid AND status = :st", Long.class)
                .setParameter("oid", orderId).setParameter("st", status).getSingleResult();
    }

    private int riderActiveOrders(UUID riderId) {
        return em.createQuery("SELECT r.activeOrders FROM RiderEntity r WHERE r.id = :id", Integer.class)
                .setParameter("id", riderId).getSingleResult();
    }
}
