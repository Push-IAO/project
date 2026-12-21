package com.tomato.live;

import com.tomato.config.RedisKeys;
import com.tomato.config.RedisScripts;
import com.tomato.entities.DelayReason;
import com.tomato.entities.Role;
import com.tomato.service.AuthService;
import com.tomato.service.DispatchAttemptService;
import com.tomato.service.DispatchQueueService;
import com.tomato.service.DispatchWorkerService;
import com.tomato.service.RedisLuaExecutor;
import com.tomato.service.RiderLocationService;
import com.tomato.utils.HmacVerifier;
import com.tomato.utils.UuidV7;
import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.vertx.redis.client.Command;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Live integration tests covering payment webhook edge cases, rider capacity enforcement,
 * offer expiry sweep, expanding radii, DLQ + DISPATCH_NO_RIDER, Redis NOSCRIPT reload,
 * cold-miss recovery, SSE Bearer/terminal behavior, and admin support delay ops API.
 */
@Tag("live")
@QuarkusTest
@TestProfile(LiveIntegrationTestProfile.class)
class LiveDispatchPaymentsAndSupportIntegrationTest {

    private static final String WEBHOOK_SECRET = "whsec_aiopen_r2_test";

    @Inject
    RedisDataSource redis;

    @Inject
    RedisLuaExecutor lua;

    @Inject
    AuthService authService;

    @Inject
    RiderLocationService locationService;

    @Inject
    DispatchAttemptService dispatchAttemptService;

    @Inject
    DispatchQueueService dispatchQueueService;

    @Inject
    DispatchWorkerService dispatchWorkerService;

    @Inject
    EntityManager em;

    @Test
    void paymentWebhookCoversAllEdgeCasesAndAuditRows() {
        Response actors = provisionActors(0, 1, 1, 2);
        String restId = actors.path("restaurants[0].id");
        String custTok = actors.path("customers[0].token");

        String orderId = given().header("Authorization", "Bearer " + custTok)
                .header("Idempotency-Key", "pay-" + UUID.randomUUID()).contentType(ContentType.JSON)
                .body(Map.of("restaurant_id", restId, "dropoff_lat", 12.99, "dropoff_lng", 77.61,
                        "items", List.of(Map.of("name", "Pasta", "quantity", 1, "unit_price", 25.00))))
                .when().post("/api/orders")
                .then().statusCode(201).extract().path("id");

        long now = Instant.now().getEpochSecond();

        // Missing header -> 401.
        given().contentType(ContentType.JSON).body("{}")
                .when().post("/api/payments/webhook")
                .then().statusCode(401).body("code", equalTo("INVALID_SIGNATURE"));

        // Stale timestamp -> 401.
        byte[] staleBytes = "{\"id\":\"evt_stale\",\"type\":\"payment.succeeded\"}".getBytes(StandardCharsets.UTF_8);
        given().header("X-Signature", HmacVerifier.sign(WEBHOOK_SECRET, now - 400, staleBytes))
                .contentType(ContentType.JSON).body(staleBytes)
                .when().post("/api/payments/webhook")
                .then().statusCode(401).body("code", equalTo("INVALID_SIGNATURE"));

        // Valid sig + malformed JSON -> 400.
        byte[] badJson = "{not-json".getBytes(StandardCharsets.UTF_8);
        given().header("X-Signature", HmacVerifier.sign(WEBHOOK_SECRET, now, badJson))
                .contentType(ContentType.JSON).body(badJson)
                .when().post("/api/payments/webhook")
                .then().statusCode(400);

        // Missing id/type -> 400 INVALID_WEBHOOK_PAYLOAD.
        byte[] missingType = "{\"id\":\"evt_mt\"}".getBytes(StandardCharsets.UTF_8);
        given().header("X-Signature", HmacVerifier.sign(WEBHOOK_SECRET, now, missingType))
                .contentType(ContentType.JSON).body(missingType)
                .when().post("/api/payments/webhook")
                .then().statusCode(400).body("code", equalTo("INVALID_WEBHOOK_PAYLOAD"));

        // Non-payment.succeeded -> 200 IGNORED (persisted).
        String failedId = "evt_fail_" + UUID.randomUUID();
        byte[] failedBody = ("{\"id\":\"" + failedId + "\",\"type\":\"payment.failed\",\"data\":{\"order_id\":\"" + orderId + "\",\"amount\":25.00}}").getBytes(StandardCharsets.UTF_8);
        given().header("X-Signature", HmacVerifier.sign(WEBHOOK_SECRET, now, failedBody))
                .contentType(ContentType.JSON).body(failedBody)
                .when().post("/api/payments/webhook")
                .then().statusCode(200).body("status", equalTo("IGNORED"));
        assertEquals("IGNORED", paymentAuditStatus(failedId));

        // payment.succeeded missing data -> 400 INVALID_PAYMENT_DATA (audited).
        String invId = "evt_inv_" + UUID.randomUUID();
        byte[] invBody = ("{\"id\":\"" + invId + "\",\"type\":\"payment.succeeded\",\"data\":{}}").getBytes(StandardCharsets.UTF_8);
        given().header("X-Signature", HmacVerifier.sign(WEBHOOK_SECRET, now, invBody))
                .contentType(ContentType.JSON).body(invBody)
                .when().post("/api/payments/webhook")
                .then().statusCode(400).body("code", equalTo("INVALID_PAYMENT_DATA"));
        assertEquals("INVALID_DATA", paymentAuditStatus(invId));

        // Unknown order_id -> 404 ORDER_NOT_FOUND (audited).
        String nfId = "evt_nf_" + UUID.randomUUID();
        byte[] nfBody = ("{\"id\":\"" + nfId + "\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"" + UUID.randomUUID() + "\",\"amount\":25.00}}").getBytes(StandardCharsets.UTF_8);
        given().header("X-Signature", HmacVerifier.sign(WEBHOOK_SECRET, now, nfBody))
                .contentType(ContentType.JSON).body(nfBody)
                .when().post("/api/payments/webhook")
                .then().statusCode(404).body("code", equalTo("ORDER_NOT_FOUND"));
        assertEquals("ORDER_NOT_FOUND", paymentAuditStatus(nfId));

        // Decimal scale equivalence: 25.0 matches 25.00.
        String okId = "evt_scale_" + UUID.randomUUID();
        byte[] okBody = ("{\"id\":\"" + okId + "\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"" + orderId + "\",\"amount\":25.0}}").getBytes(StandardCharsets.UTF_8);
        given().header("X-Signature", HmacVerifier.sign(WEBHOOK_SECRET, now, okBody))
                .contentType(ContentType.JSON).body(okBody)
                .when().post("/api/payments/webhook")
                .then().statusCode(200).body("status", equalTo("PROCESSED"));
        assertEquals("PROCESSED", paymentAuditStatus(okId));
    }

    @Test
    void riderCapacityLimitColdMissRecoveryAndScriptReloadWork() {
        Response actors = provisionActors(2, 1, 1, 2);
        String rider1Id = actors.path("riders[0].id");
        String rider1Tok = actors.path("riders[0].token");
        String rider2Id = actors.path("riders[1].id");
        String rider2Tok = actors.path("riders[1].token");
        String restId = actors.path("restaurants[0].id");
        String custTok = actors.path("customers[0].token");

        // Cross-rider RBAC -> 403.
        given().header("Authorization", "Bearer " + rider2Tok).contentType(ContentType.JSON)
                .body(Map.of("lat", 12.97, "lng", 77.59))
                .when().post("/api/riders/" + rider1Id + "/location")
                .then().statusCode(403);
        given().header("Authorization", "Bearer " + rider2Tok)
                .when().get("/api/riders/" + rider1Id + "/offers")
                .then().statusCode(403);

        // Non-existent rider cold ping -> 404.
        String adminTok = authService.mintToken(UUID.randomUUID(), Role.ADMIN, "admin@t.local");
        given().header("Authorization", "Bearer " + adminTok).contentType(ContentType.JSON)
                .body(Map.of("lat", 12.97, "lng", 77.59))
                .when().post("/api/riders/" + UUID.randomUUID() + "/location")
                .then().statusCode(404).body("code", equalTo("RIDER_NOT_FOUND"));

        // Invalid coords -> 400.
        given().header("Authorization", "Bearer " + rider1Tok).contentType(ContentType.JSON)
                .body(Map.of("lat", 95.0, "lng", 77.59))
                .when().post("/api/riders/" + rider1Id + "/location")
                .then().statusCode(400).body("code", equalTo("VALIDATION_ERROR"));

        // Force Redis NOSCRIPT reload by flushing cached scripts, then ping with cold rider meta deleted.
        redis.execute(Command.SCRIPT, "FLUSH");
        redis.key(String.class).del(RedisKeys.riderMeta(UUID.fromString(rider1Id)));
        given().header("Authorization", "Bearer " + rider1Tok).contentType(ContentType.JSON)
                .body(Map.of("lat", 12.9716, "lng", 77.5946))
                .when().post("/api/riders/" + rider1Id + "/location")
                .then().statusCode(200).body("status", equalTo("ONLINE"));
        assertEquals("2", redis.hash(String.class).hget(RedisKeys.riderMeta(UUID.fromString(rider1Id)), "capacity"));

        // Also confirm fresh ping is NOT evicted by sweepOfflineRiders().
        locationService.sweepOfflineRiders();
        assertEquals("1", redis.hash(String.class).hget(RedisKeys.riderMeta(UUID.fromString(rider1Id)), "online"));

        // Capacity=2 enforcement: 2 accepts succeed, 3rd returns 409 RIDER_AT_CAPACITY.
        UUID r1Uuid = UUID.fromString(rider1Id);
        List<String> orders = List.of(
                createReadyOrderWithoutDispatch(custTok, restId),
                createReadyOrderWithoutDispatch(custTok, restId),
                createReadyOrderWithoutDispatch(custTok, restId)
        );
        String off1 = seedPendingOffer(UUID.fromString(orders.get(0)), r1Uuid, 30);
        String off2 = seedPendingOffer(UUID.fromString(orders.get(1)), r1Uuid, 30);
        String off3 = seedPendingOffer(UUID.fromString(orders.get(2)), r1Uuid, 30);

        given().header("Authorization", "Bearer " + rider1Tok)
                .when().post("/api/riders/" + rider1Id + "/offers/" + off1 + "/accept")
                .then().statusCode(200).body("active_orders", equalTo(1));
        given().header("Authorization", "Bearer " + rider1Tok)
                .when().post("/api/riders/" + rider1Id + "/offers/" + off2 + "/accept")
                .then().statusCode(200).body("active_orders", equalTo(2));
        given().header("Authorization", "Bearer " + rider1Tok)
                .when().post("/api/riders/" + rider1Id + "/offers/" + off3 + "/accept")
                .then().statusCode(409).body("code", equalTo("RIDER_AT_CAPACITY"));

        // Cold active-order coords cache fallback on ping.
        redis.key(String.class).del(RedisKeys.riderActiveCoords(r1Uuid));
        given().header("Authorization", "Bearer " + rider1Tok).contentType(ContentType.JSON)
                .body(Map.of("lat", 12.9750, "lng", 77.5980))
                .when().post("/api/riders/" + rider1Id + "/location")
                .then().statusCode(200).body("active_orders", equalTo(2));
        assertTrue(redis.key(String.class).exists(RedisKeys.riderActiveCoords(r1Uuid)));

        // Accepting/declining non-existent or already-accepted offer -> 409 OFFER_UNAVAILABLE.
        given().header("Authorization", "Bearer " + rider1Tok)
                .when().post("/api/riders/" + rider1Id + "/offers/" + off1 + "/accept")
                .then().statusCode(409).body("code", equalTo("OFFER_UNAVAILABLE"));
        given().header("Authorization", "Bearer " + rider1Tok)
                .when().post("/api/riders/" + rider1Id + "/offers/" + off1 + "/decline")
                .then().statusCode(409).body("code", equalTo("OFFER_UNAVAILABLE"));
        given().header("Authorization", "Bearer " + rider1Tok)
                .when().post("/api/riders/" + rider1Id + "/offers/" + UUID.randomUUID() + "/accept")
                .then().statusCode(409).body("code", equalTo("OFFER_UNAVAILABLE"));

        // Empty dirty set flush is a safe no-op.
        redis.key(String.class).del(RedisKeys.RIDERS_DIRTY);
        locationService.flushDirtyLocations();

        // Direct Lua execution sanity check (script already reloaded cleanly).
        assertNotNull(lua.eval(RedisScripts.RELEASE_RIDER_SLOT,
                List.of(RedisKeys.riderMeta(r1Uuid), RedisKeys.riderActiveOrders(r1Uuid), RedisKeys.riderActiveCoords(r1Uuid)),
                List.of(orders.get(0))));
    }

    @Test
    void offerExpiryDlqExpandingRadiusAndRetryQueueWork() throws Exception {
        // Place isolated restaurant far away (28.6139, 77.2090 - Delhi) so Bangalore riders don't match.
        Response actors = given().contentType(ContentType.JSON)
                .body(Map.of("riders", 1, "restaurants", 1, "customers", 1,
                        "near", Map.of("lat", 28.6139, "lng", 77.2090), "rider_capacity", 2))
                .when().post("/api/eval/actors")
                .then().statusCode(200).extract().response();

        String restId = actors.path("restaurants[0].id");
        String custTok = actors.path("customers[0].token");
        String riderId = actors.path("riders[0].id");
        String riderTok = actors.path("riders[0].token");

        // No online riders near Delhi -> max attempts routes to DLQ and persists DISPATCH_NO_RIDER.
        String noRiderOrderId = createReadyOrderWithoutDispatch(custTok, restId);
        long dlqBefore = redis.stream(String.class).xlen(RedisKeys.DISPATCH_DLQ);
        dispatchAttemptService.dispatchOrder(UUID.fromString(noRiderOrderId), 10);
        long dlqAfter = redis.stream(String.class).xlen(RedisKeys.DISPATCH_DLQ);
        assertTrue(dlqAfter > dlqBefore, "Expected message pushed to dispatch:dlq");

        String reason = em.createNativeQuery(
                        "SELECT reason_code FROM delay_classifications WHERE order_id = :oid", String.class)
                .setParameter("oid", UUID.fromString(noRiderOrderId))
                .getSingleResult();
        assertEquals(DelayReason.DISPATCH_NO_RIDER.name(), reason);

        // Place rider ~5 km away (outside 3 km, inside 6 km expanding radius).
        given().header("Authorization", "Bearer " + riderTok).contentType(ContentType.JSON)
                .body(Map.of("lat", 28.6589, "lng", 77.2090))
                .when().post("/api/riders/" + riderId + "/location")
                .then().statusCode(200);

        // Schedule delayed retry in ZSET and let sweep promote it!
        String radiusOrderId = createReadyOrderWithoutDispatch(custTok, restId);
        dispatchQueueService.scheduleRetry(UUID.fromString(radiusOrderId), 1, System.currentTimeMillis() - 100L);
        dispatchWorkerService.sweepExpiredOffersAndRetries();

        String offerId = awaitOfferId(riderId, riderTok, radiusOrderId, 8_000);
        assertNotNull(offerId, "Expanding radius (6 km) should discover rider ~5 km away");

        // Wait past 3s offer TTL (live test profile) and trigger sweep -> status becomes EXPIRED.
        Thread.sleep(3_300L);
        dispatchWorkerService.sweepExpiredOffersAndRetries();
        String offerStatus = "PENDING";
        long deadline = System.currentTimeMillis() + 5_000L;
        while (System.currentTimeMillis() < deadline) {
            offerStatus = em.createNativeQuery(
                            "SELECT status FROM dispatch_offers WHERE id = :id", String.class)
                    .setParameter("id", UUID.fromString(offerId))
                    .getSingleResult();
            if ("EXPIRED".equals(offerStatus)) {
                break;
            }
            Thread.sleep(200L);
        }
        assertEquals("EXPIRED", offerStatus);
    }

    @Test
    void supportOpsDelaysAndSseBearerTerminalCloseWork() throws Exception {
        Response actors = provisionActors(0, 1, 2, 2);
        String restId = actors.path("restaurants[0].id");
        String cust1Tok = actors.path("customers[0].token");
        String cust2Tok = actors.path("customers[1].token");
        String adminTok = authService.mintToken(UUID.randomUUID(), Role.ADMIN, "admin@t.local");

        String orderId = given().header("Authorization", "Bearer " + cust1Tok)
                .header("Idempotency-Key", "sup-" + UUID.randomUUID()).contentType(ContentType.JSON)
                .body(Map.of("restaurant_id", restId, "dropoff_lat", 12.99, "dropoff_lng", 77.61,
                        "items", List.of(Map.of("name", "Curry", "quantity", 1, "unit_price", 12.00))))
                .when().post("/api/orders")
                .then().statusCode(201).extract().path("id");

        // Support RBAC & validation.
        given().header("Authorization", "Bearer " + cust2Tok).contentType(ContentType.JSON)
                .body(Map.of("order_id", orderId, "question", "Where?"))
                .when().post("/api/support/ask")
                .then().statusCode(403);
        given().header("Authorization", "Bearer " + adminTok).contentType(ContentType.JSON)
                .body(Map.of("order_id", UUID.randomUUID(), "question", "Where?"))
                .when().post("/api/support/ask")
                .then().statusCode(404);
        given().header("Authorization", "Bearer " + cust1Tok).contentType(ContentType.JSON)
                .body(Map.of("order_id", orderId, "question", "  "))
                .when().post("/api/support/ask")
                .then().statusCode(400);

        // Ops delay endpoint: customer forbidden, admin allowed.
        given().header("Authorization", "Bearer " + cust1Tok)
                .when().get("/api/support/delays")
                .then().statusCode(403);
        given().header("Authorization", "Bearer " + adminTok)
                .when().get("/api/support/delays?limit=10")
                .then().statusCode(200).body("size()", greaterThanOrEqualTo(1));

        // Cancel order so it is terminal, then connect SSE via Authorization: Bearer header.
        given().header("Authorization", "Bearer " + cust1Tok).contentType(ContentType.JSON)
                .body(Map.of("status", "CANCELLED", "reason", "Test terminal SSE"))
                .when().post("/api/orders/" + orderId + "/status")
                .then().statusCode(200);

        // Unauthorized SSE -> 403.
        given().header("Authorization", "Bearer " + cust2Tok)
                .when().get("/api/orders/" + orderId + "/track")
                .then().statusCode(403);

        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:8081/api/orders/" + orderId + "/track"))
                .header("Authorization", "Bearer " + cust1Tok)
                .timeout(Duration.ofSeconds(5))
                .GET()
                .build();
        HttpResponse<java.io.InputStream> resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
        assertEquals(200, resp.statusCode());
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(resp.body(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
            }
        }
        String sseBody = sb.toString();
        assertTrue(sseBody.contains("event:snapshot"), "Expected snapshot event: " + sseBody);
        assertTrue(sseBody.contains("CANCELLED"), "Expected CANCELLED terminal state: " + sseBody);
    }

    private Response provisionActors(int riders, int restaurants, int customers, int cap) {
        return given().contentType(ContentType.JSON)
                .body(Map.of("riders", riders, "restaurants", restaurants, "customers", customers,
                        "near", Map.of("lat", 12.9716, "lng", 77.5946), "rider_capacity", cap))
                .when().post("/api/eval/actors")
                .then().statusCode(200).extract().response();
    }

    private String createReadyOrderWithoutDispatch(String custTok, String restId) {
        String oid = given().header("Authorization", "Bearer " + custTok)
                .header("Idempotency-Key", "rd-" + UUID.randomUUID()).contentType(ContentType.JSON)
                .body(Map.of("restaurant_id", restId, "dropoff_lat", 12.99, "dropoff_lng", 77.61,
                        "items", List.of(Map.of("name", "Dish", "quantity", 1, "unit_price", 10.00))))
                .when().post("/api/orders")
                .then().statusCode(201).extract().path("id");
        markPaidAndReady(UUID.fromString(oid));
        return oid;
    }

    @Transactional
    void markPaidAndReady(UUID orderId) {
        em.createNativeStatement("UPDATE orders SET payment_status = 'SUCCEEDED', status = 'READY', paid_at = NOW(), accepted_at = NOW(), ready_at = NOW() WHERE id = :oid")
                .setParameter("oid", orderId).execute();
    }

    @Transactional
    String seedPendingOffer(UUID orderId, UUID riderId, int ttlSeconds) {
        UUID offerId = UuidV7.next();
        em.createNativeStatement("""
                        INSERT INTO dispatch_offers (id, order_id, rider_id, status, distance_km, expires_at, created_at)
                        VALUES (:id, :orderId, :riderId, 'PENDING', 0.4, NOW() + make_interval(secs => :ttl), NOW())
                        """)
                .setParameter("id", offerId)
                .setParameter("orderId", orderId)
                .setParameter("riderId", riderId)
                .setParameter("ttl", ttlSeconds)
                .execute();
        return offerId.toString();
    }

    private String paymentAuditStatus(String eventId) {
        return em.createNativeQuery("SELECT status FROM payment_events WHERE event_id = :id", String.class)
                .setParameter("id", eventId).getSingleResult();
    }

    private String awaitOfferId(String riderId, String token, String expectedOrderId, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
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
            Thread.sleep(250);
        }
        return null;
    }
}
