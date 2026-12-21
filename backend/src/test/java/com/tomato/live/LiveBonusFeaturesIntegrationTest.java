package com.tomato.live;

import com.tomato.config.RedisKeys;
import com.tomato.entities.Role;
import com.tomato.service.AuthService;
import com.tomato.service.DispatchAttemptService;
import com.tomato.service.SurgeService;
import com.tomato.utils.UuidV7;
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

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Live integration tests for Bonus features: route batching (2 orders on 1 route to 1 rider)
 * and surge-aware dispatch assignment + ADMIN ops surge snapshot endpoint.
 */
@Tag("live")
@QuarkusTest
@TestProfile(LiveIntegrationTestProfile.class)
class LiveBonusFeaturesIntegrationTest {

    @Inject
    RedisDataSource redis;

    @Inject
    AuthService authService;

    @Inject
    DispatchAttemptService dispatchAttemptService;

    @Inject
    SurgeService surgeService;

    @Inject
    EntityManager em;

    @Test
    void routeBatchingPairsTwoCoRoutedOrdersWithSharedBatchGroupId() {
        // Isolated coordinates (19.0760, 72.8777 - Mumbai) so no other tests' riders match.
        double restLat = 19.0760;
        double restLng = 72.8777;
        Response actors = given().contentType(ContentType.JSON)
                .body(Map.of("riders", 1, "restaurants", 1, "customers", 1,
                        "near", Map.of("lat", restLat, "lng", restLng), "rider_capacity", 2))
                .when().post("/api/eval/actors")
                .then().statusCode(200).extract().response();

        String restId = actors.path("restaurants[0].id");
        String custTok = actors.path("customers[0].token");
        String riderId = actors.path("riders[0].id");
        String riderTok = actors.path("riders[0].token");
        UUID riderUuid = UUID.fromString(riderId);

        // Rider comes online at restaurant.
        given().header("Authorization", "Bearer " + riderTok)
                .contentType(ContentType.JSON)
                .body(Map.of("lat", restLat, "lng", restLng))
                .when().post("/api/riders/" + riderId + "/location")
                .then().statusCode(200);

        // Order A: north-east dropoff.
        UUID orderA = createReadyOrder(custTok, restId, 19.0950, 72.8950);
        dispatchAttemptService.dispatchOrder(orderA, 1);
        String offerA = awaitOfferId(riderId, riderTok, orderA.toString());
        assertNotNull(offerA);
        given().header("Authorization", "Bearer " + riderTok)
                .when().post("/api/riders/" + riderId + "/offers/" + offerA + "/accept")
                .then().statusCode(200).body("active_orders", equalTo(1));

        // Order B: same restaurant, aligned north-east dropoff -> batched onto same rider!
        UUID orderB = createReadyOrder(custTok, restId, 19.1000, 72.9000);
        // Refresh rider heartbeat (live test profile evicts silent riders after 4s) right before dispatching Order B.
        given().header("Authorization", "Bearer " + riderTok)
                .contentType(ContentType.JSON)
                .body(Map.of("lat", restLat, "lng", restLng))
                .when().post("/api/riders/" + riderId + "/location")
                .then().statusCode(200);
        dispatchAttemptService.dispatchOrder(orderB, 1);
        Response offersResp = given().header("Authorization", "Bearer " + riderTok)
                .when().get("/api/riders/" + riderId + "/offers")
                .then().statusCode(200).extract().response();
        List<Map<String, Object>> offers = offersResp.path("offers");
        assertEquals(1, offers.size());
        Map<String, Object> offerBMap = offers.get(0);
        assertEquals(orderB.toString(), offerBMap.get("order_id"));
        assertEquals(true, offerBMap.get("is_batched"), "Expected second co-routed order to be batched");
        assertNotNull(offerBMap.get("batch_group_id"), "Expected batch_group_id on batched offer");
        String offerB = String.valueOf(offerBMap.get("offer_id"));

        // Accept batched Order B -> BOTH Order A and Order B share the exact same batch_group_id!
        String batchGroupId = given().header("Authorization", "Bearer " + riderTok)
                .when().post("/api/riders/" + riderId + "/offers/" + offerB + "/accept")
                .then()
                .statusCode(200)
                .body("active_orders", equalTo(2))
                .body("batch_group_id", notNullValue())
                .extract().path("batch_group_id");

        UUID groupA = em.createQuery("SELECT o.batchGroupId FROM OrderEntity o WHERE o.id = :id", UUID.class)
                .setParameter("id", orderA).getSingleResult();
        UUID groupB = em.createQuery("SELECT o.batchGroupId FROM OrderEntity o WHERE o.id = :id", UUID.class)
                .setParameter("id", orderB).getSingleResult();
        assertEquals(UUID.fromString(batchGroupId), groupA, "Order A must inherit shared batch_group_id");
        assertEquals(UUID.fromString(batchGroupId), groupB, "Order B must hold shared batch_group_id");
        assertEquals(2, em.createQuery("SELECT r.activeOrders FROM RiderEntity r WHERE r.id = :id", Integer.class)
                .setParameter("id", riderUuid).getSingleResult());
    }

    @Test
    void surgeTracksZoneDemandRecordsMultiplierAndProtectsOpsEndpoint() {
        // Isolated coordinates (22.5726, 88.3639 - Kolkata).
        double lat = 22.5726;
        double lng = 88.3639;
        Response actors = given().contentType(ContentType.JSON)
                .body(Map.of("riders", 1, "restaurants", 1, "customers", 1,
                        "near", Map.of("lat", lat, "lng", lng), "rider_capacity", 2))
                .when().post("/api/eval/actors")
                .then().statusCode(200).extract().response();

        String restId = actors.path("restaurants[0].id");
        String custTok = actors.path("customers[0].token");
        String riderId = actors.path("riders[0].id");
        String riderTok = actors.path("riders[0].token");
        String adminTok = authService.mintToken(UUID.randomUUID(), Role.ADMIN, "admin@tomato.local");

        // Customer cannot view ops surge endpoint.
        given().header("Authorization", "Bearer " + custTok)
                .when().get("/api/ops/surge?lat=" + lat + "&lng=" + lng)
                .then().statusCode(403);

        // Bring 1 rider online and spike 4 READY demand entries in the cell (ratio = 4.0 -> 2.00x surge).
        given().header("Authorization", "Bearer " + riderTok)
                .contentType(ContentType.JSON)
                .body(Map.of("lat", lat, "lng", lng))
                .when().post("/api/riders/" + riderId + "/location")
                .then().statusCode(200);

        UUID targetOrder = createReadyOrder(custTok, restId, lat + 0.015, lng + 0.015);
        surgeService.recordReadyDemand(targetOrder, lat, lng);
        surgeService.recordReadyDemand(UuidV7.next(), lat, lng);
        surgeService.recordReadyDemand(UuidV7.next(), lat, lng);
        surgeService.recordReadyDemand(UuidV7.next(), lat, lng);

        given().header("Authorization", "Bearer " + adminTok)
                .when().get("/api/ops/surge?lat=" + lat + "&lng=" + lng)
                .then()
                .statusCode(200)
                .body("ready_demand", equalTo(4))
                .body("available_riders", equalTo(1))
                .body("surge_multiplier", greaterThan(1.0F));

        // Dispatch records surge multiplier on offer and copies it to order on accept.
        dispatchAttemptService.dispatchOrder(targetOrder, 1);
        String offerId = awaitOfferId(riderId, riderTok, targetOrder.toString());
        assertNotNull(offerId);

        BigDecimal offerSurge = em.createQuery("SELECT d.surgeMultiplier FROM DispatchOfferEntity d WHERE d.id = :id", BigDecimal.class)
                .setParameter("id", UUID.fromString(offerId)).getSingleResult();
        assertTrue(offerSurge.compareTo(BigDecimal.ONE) > 0, "Expected surge multiplier > 1.00 on offer, got " + offerSurge);

        given().header("Authorization", "Bearer " + riderTok)
                .when().post("/api/riders/" + riderId + "/offers/" + offerId + "/accept")
                .then().statusCode(200);

        BigDecimal orderSurge = em.createQuery("SELECT o.surgeMultiplier FROM OrderEntity o WHERE o.id = :id", BigDecimal.class)
                .setParameter("id", targetOrder).getSingleResult();
        assertEquals(0, offerSurge.compareTo(orderSurge), "Order must persist winning offer surge multiplier");
    }

    private UUID createReadyOrder(String custTok, String restId, double dropLat, double dropLng) {
        String oid = given().header("Authorization", "Bearer " + custTok)
                .header("Idempotency-Key", "bonus-" + UUID.randomUUID()).contentType(ContentType.JSON)
                .body(Map.of("restaurant_id", restId, "dropoff_lat", dropLat, "dropoff_lng", dropLng,
                        "items", List.of(Map.of("name", "Biryani", "quantity", 1, "unit_price", 15.00))))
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

    private String awaitOfferId(String riderId, String token, String expectedOrderId) {
        Response r = given().header("Authorization", "Bearer " + token)
                .when().get("/api/riders/" + riderId + "/offers")
                .then().statusCode(200).extract().response();
        List<Map<String, Object>> offers = r.path("offers");
        if (offers != null) {
            for (Map<String, Object> o : offers) {
                if (expectedOrderId.equals(o.get("order_id"))) {
                    return String.valueOf(o.get("offer_id"));
                }
            }
        }
        return null;
    }
}
