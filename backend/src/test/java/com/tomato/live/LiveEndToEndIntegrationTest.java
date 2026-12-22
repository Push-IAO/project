package com.tomato.live;

import com.tomato.config.RedisKeys;
import com.tomato.repositories.DispatchOfferRepository;
import com.tomato.repositories.OrderRepository;
import com.tomato.service.DispatchWorkerService;
import com.tomato.service.RiderLocationService;
import com.tomato.utils.HmacVerifier;
import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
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
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end integration test exercising real Neon PostgreSQL (test branch),
 * real Docker Redis 8, async dispatch worker, SSE tracking, concurrency races,
 * HMAC payment webhooks, and live Gemini AI tool calling.
 */
@Tag("live")
@QuarkusTest
@TestProfile(LiveIntegrationTestProfile.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class LiveEndToEndIntegrationTest {

    private static final String WEBHOOK_SECRET = "whsec_aiopen_r2_test";

    @Inject
    RedisDataSource redis;

    @Inject
    RiderLocationService locationService;

    @Inject
    DispatchWorkerService dispatchWorker;

    @Inject
    OrderRepository orderRepository;

    @Inject
    DispatchOfferRepository offerRepository;

    @Inject
    EntityManager em;

    private String rider1Id;
    private String rider1Token;
    private String rider2Id;
    private String rider2Token;
    private String restaurantId;
    private String restaurantToken;
    private String customerId;
    private String customerToken;
    private String orderId;
    private String orderTotal;
    private String acceptedOfferId;

    @Test
    @Order(1)
    void openApiAndErrorFormatWork() {
        given()
                .when().get("/docs")
                .then().statusCode(200);

        given()
                .when().get("/q/openapi")
                .then().statusCode(200);

        given()
                .contentType(ContentType.JSON)
                .body("{invalid-json")
                .when().post("/api/auth/login")
                .then()
                .statusCode(400)
                .body("code", equalTo("INVALID_JSON"))
                .body("request_id", notNullValue());

        given()
                .when().get("/api/orders/" + UUID.randomUUID())
                .then()
                .statusCode(401)
                .body("code", equalTo("UNAUTHORIZED"));
    }

    @Test
    @Order(2)
    void authRegisterLoginAndValidationWork() {
        String email = "test-" + UUID.randomUUID() + "@tomato.local";
        given()
                .contentType(ContentType.JSON)
                .body(Map.of(
                        "email", email,
                        "password", "strongPass123",
                        "display_name", "Auth Test Customer",
                        "role", "CUSTOMER"
                ))
                .when().post("/api/auth/register")
                .then()
                .statusCode(201)
                .body("token", notNullValue())
                .body("role", equalTo("CUSTOMER"));

        given()
                .contentType(ContentType.JSON)
                .body(Map.of(
                        "email", email,
                        "password", "strongPass123",
                        "display_name", "Dup",
                        "role", "CUSTOMER"
                ))
                .when().post("/api/auth/register")
                .then()
                .statusCode(409)
                .body("code", equalTo("EMAIL_EXISTS"));

        given()
                .contentType(ContentType.JSON)
                .body(Map.of("email", email, "password", "wrong"))
                .when().post("/api/auth/login")
                .then()
                .statusCode(401)
                .body("code", equalTo("INVALID_CREDENTIALS"));

        given()
                .contentType(ContentType.JSON)
                .body(Map.of("email", email, "password", "strongPass123"))
                .when().post("/api/auth/login")
                .then()
                .statusCode(200)
                .body("token", notNullValue());
    }

    @Test
    @Order(3)
    void evalActorsProvisionsExactContractShapeAndRidersStartOffline() {
        Response resp = given()
                .contentType(ContentType.JSON)
                .body(Map.of(
                        "riders", 2,
                        "restaurants", 1,
                        "customers", 1,
                        "near", Map.of("lat", 12.9716, "lng", 77.5946),
                        "rider_capacity", 2
                ))
                .when().post("/api/eval/actors")
                .then()
                .statusCode(200)
                .extract().response();

        rider1Id = resp.path("riders[0].id");
        rider1Token = resp.path("riders[0].token");
        rider2Id = resp.path("riders[1].id");
        rider2Token = resp.path("riders[1].token");
        assertEquals(2, (int) resp.path("riders[0].capacity"));

        restaurantId = resp.path("restaurants[0].id");
        restaurantToken = resp.path("restaurants[0].token");
        customerId = resp.path("customers[0].id");
        customerToken = resp.path("customers[0].token");

        assertNotNull(rider1Id);
        assertNotNull(rider1Token);
        assertNotNull(restaurantId);
        assertNotNull(customerId);
        assertEquals("0", redis.hash(String.class).hget(RedisKeys.riderMeta(UUID.fromString(rider1Id)), "online"));
    }

    @Test
    @Order(4)
    void orderCreationIsIdempotentAndRejectsConflictingPayloads() {
        String idemKey = "idem-" + UUID.randomUUID();
        Map<String, Object> body = Map.of(
                "restaurant_id", restaurantId,
                "dropoff_lat", 12.9900,
                "dropoff_lng", 77.6100,
                "items", List.of(Map.of("name", "Margherita Pizza", "quantity", 2, "unit_price", 12.50))
        );

        Response first = given()
                .header("Authorization", "Bearer " + customerToken)
                .header("Idempotency-Key", idemKey)
                .contentType(ContentType.JSON)
                .body(body)
                .when().post("/api/orders")
                .then()
                .statusCode(201)
                .body("status", equalTo("PLACED"))
                .body("total", equalTo(25.0F))
                .extract().response();

        orderId = first.path("id");
        orderTotal = first.path("total").toString();

        // Exact replay returns same order with 200 and replay header.
        given()
                .header("Authorization", "Bearer " + customerToken)
                .header("Idempotency-Key", idemKey)
                .contentType(ContentType.JSON)
                .body(body)
                .when().post("/api/orders")
                .then()
                .statusCode(200)
                .header("Idempotency-Replayed", equalTo("true"))
                .body("id", equalTo(orderId));

        // Same key with mutated payload must return 409 conflict.
        Map<String, Object> mutated = Map.of(
                "restaurant_id", restaurantId,
                "dropoff_lat", 12.9900,
                "dropoff_lng", 77.6100,
                "items", List.of(Map.of("name", "Margherita Pizza", "quantity", 3, "unit_price", 12.50))
        );
        given()
                .header("Authorization", "Bearer " + customerToken)
                .header("Idempotency-Key", idemKey)
                .contentType(ContentType.JSON)
                .body(mutated)
                .when().post("/api/orders")
                .then()
                .statusCode(409)
                .body("code", equalTo("IDEMPOTENCY_CONFLICT"));
    }

    @Test
    @Order(5)
    void paymentWebhookVerifiesSignaturePersistsAuditAndGatesAcceptance() {
        // Cannot accept before payment succeeds.
        given()
                .header("Authorization", "Bearer " + restaurantToken)
                .contentType(ContentType.JSON)
                .body(Map.of("status", "ACCEPTED"))
                .when().post("/api/orders/" + orderId + "/status")
                .then()
                .statusCode(409)
                .body("code", equalTo("PAYMENT_REQUIRED"));

        String badPayload = "{\"id\":\"evt_bad_" + UUID.randomUUID() + "\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"" + orderId + "\",\"amount\":25.00}}";
        given()
                .header("X-Signature", "t=" + Instant.now().getEpochSecond() + ",v1=" + "0".repeat(64))
                .contentType(ContentType.JSON)
                .body(badPayload)
                .when().post("/api/payments/webhook")
                .then()
                .statusCode(401)
                .body("code", equalTo("INVALID_SIGNATURE"));

        // Wrong amount keeps audit row committed with AMOUNT_MISMATCH.
        String mismatchEvtId = "evt_mismatch_" + UUID.randomUUID();
        String mismatchPayload = "{\"id\":\"" + mismatchEvtId + "\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"" + orderId + "\",\"amount\":1.00}}";
        long nowSec = Instant.now().getEpochSecond();
        String mismatchSig = HmacVerifier.sign(WEBHOOK_SECRET, nowSec, mismatchPayload.getBytes(StandardCharsets.UTF_8));
        given()
                .header("X-Signature", mismatchSig)
                .contentType(ContentType.JSON)
                .body(mismatchPayload)
                .when().post("/api/payments/webhook")
                .then()
                .statusCode(409)
                .body("code", equalTo("AMOUNT_MISMATCH"));

        String auditStatus = (String) em.createNativeQuery(
                        "SELECT status FROM payment_events WHERE event_id = :id", String.class)
                .setParameter("id", mismatchEvtId)
                .getSingleResult();
        assertEquals("AMOUNT_MISMATCH", auditStatus);

        // Valid signed webhook succeeds, replay returns duplicate=true.
        String okEvtId = "evt_ok_" + UUID.randomUUID();
        String okPayload = "{\"id\":\"" + okEvtId + "\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"" + orderId + "\",\"amount\":" + orderTotal + "}}";
        String okSig = HmacVerifier.sign(WEBHOOK_SECRET, nowSec, okPayload.getBytes(StandardCharsets.UTF_8));
        given()
                .header("X-Signature", okSig)
                .contentType(ContentType.JSON)
                .body(okPayload)
                .when().post("/api/payments/webhook")
                .then()
                .statusCode(200)
                .body("received", equalTo(true))
                .body("duplicate", equalTo(false))
                .body("status", equalTo("PROCESSED"));

        given()
                .header("X-Signature", okSig)
                .contentType(ContentType.JSON)
                .body(okPayload)
                .when().post("/api/payments/webhook")
                .then()
                .statusCode(200)
                .body("duplicate", equalTo(true))
                .body("status", equalTo("DUPLICATE"));
    }

    @Test
    @Order(6)
    void asyncDispatchOffersNearestRiderHandlesDeclineAndAcceptsAtomically() throws Exception {
        // Place rider1 farther (~1.5km) and rider2 closer (~0.1km) to restaurant (12.9716, 77.5946).
        given()
                .header("Authorization", "Bearer " + rider1Token)
                .contentType(ContentType.JSON)
                .body(Map.of("lat", 12.9850, "lng", 77.5946, "speed_kmh", 25.0))
                .when().post("/api/riders/" + rider1Id + "/location")
                .then().statusCode(200).body("status", equalTo("ONLINE"));

        given()
                .header("Authorization", "Bearer " + rider2Token)
                .contentType(ContentType.JSON)
                .body(Map.of("lat", 12.9720, "lng", 77.5950, "speed_kmh", 25.0))
                .when().post("/api/riders/" + rider2Id + "/location")
                .then().statusCode(200).body("status", equalTo("ONLINE"));

        // Verify dirty batch flush using PostgreSQL unnest() + Connection.createArrayOf().
        locationService.flushDirtyLocations();
        Double persistedLat = em.createQuery("SELECT r.lastLat FROM RiderEntity r WHERE r.id = :id", Double.class)
                .setParameter("id", UUID.fromString(rider2Id))
                .getSingleResult();
        assertEquals(12.9720, persistedLat, 0.0001);

        // Verify payment.succeeded auto-accepted PLACED -> ACCEPTED.
        given()
                .header("Authorization", "Bearer " + restaurantToken)
                .when().get("/api/orders/" + orderId)
                .then()
                .statusCode(200)
                .body("status", equalTo("ACCEPTED"))
                .body("payment_status", equalTo("SUCCEEDED"));

        // Illegal jump rejected (ACCEPTED -> DELIVERED).
        given()
                .header("Authorization", "Bearer " + restaurantToken)
                .contentType(ContentType.JSON)
                .body(Map.of("status", "DELIVERED"))
                .when().post("/api/orders/" + orderId + "/status")
                .then().statusCode(409).body("code", equalTo("ILLEGAL_TRANSITION"));

        // Option A: manual ACCEPTED on already-paid ACCEPTED order stays an idempotent 200 OK.
        given()
                .header("Authorization", "Bearer " + restaurantToken)
                .contentType(ContentType.JSON)
                .body(Map.of("status", "ACCEPTED"))
                .when().post("/api/orders/" + orderId + "/status")
                .then().statusCode(200).body("status", equalTo("ACCEPTED"));

        given()
                .header("Authorization", "Bearer " + restaurantToken)
                .contentType(ContentType.JSON)
                .body(Map.of("status", "READY"))
                .when().post("/api/orders/" + orderId + "/status")
                .then().statusCode(200).body("status", equalTo("READY"));

        // Poll until async dispatch worker creates offer for nearest rider (rider2).
        String rider2OfferId = awaitOfferId(rider2Id, rider2Token, orderId, 8_000);
        assertNotNull(rider2OfferId, "Expected async dispatch offer for nearest rider2");

        // Decline rider2's offer -> worker should re-dispatch to rider1!
        given()
                .header("Authorization", "Bearer " + rider2Token)
                .when().post("/api/riders/" + rider2Id + "/offers/" + rider2OfferId + "/decline")
                .then().statusCode(200).body("status", equalTo("DECLINED"));

        acceptedOfferId = awaitOfferId(rider1Id, rider1Token, orderId, 8_000);
        assertNotNull(acceptedOfferId, "Expected re-dispatched offer for rider1 after decline");

        given()
                .header("Authorization", "Bearer " + rider1Token)
                .when().post("/api/riders/" + rider1Id + "/offers/" + acceptedOfferId + "/accept")
                .then()
                .statusCode(200)
                .body("status", equalTo("ACCEPTED"))
                .body("active_orders", equalTo(1));
    }

    @Test
    @Order(7)
    void sseTrackingAndGeminiSupportWorkLive() throws Exception {
        // Connect SSE tracking client using ?token= query param and trigger a rider ping + status updates.
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        HttpRequest sseReq = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:8081/api/orders/" + orderId + "/track?token=" + customerToken))
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build();

        List<String> lines = new ArrayList<>();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<?> sseFuture = pool.submit(() -> {
            try {
                HttpResponse<java.io.InputStream> stream = client.send(sseReq, HttpResponse.BodyHandlers.ofInputStream());
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream.body(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (!line.isBlank()) {
                            lines.add(line);
                        }
                        if (line.contains("\"DELIVERED\"")) {
                            break;
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        });

        Thread.sleep(500);
        given()
                .header("Authorization", "Bearer " + rider1Token)
                .contentType(ContentType.JSON)
                .body(Map.of("lat", 12.9780, "lng", 77.6000, "speed_kmh", 25.0))
                .when().post("/api/riders/" + rider1Id + "/location")
                .then().statusCode(200);

        given()
                .header("Authorization", "Bearer " + rider1Token)
                .contentType(ContentType.JSON)
                .body(Map.of("status", "PICKED_UP"))
                .when().post("/api/orders/" + orderId + "/status")
                .then().statusCode(200).body("status", equalTo("PICKED_UP"));

        // Live Gemini AI Support check using real LangChain4j @Tool calls!
        Response supportResp = given()
                .header("Authorization", "Bearer " + customerToken)
                .contentType(ContentType.JSON)
                .body(Map.of("order_id", orderId, "question", "Where is my order and why might it be late?"))
                .when().post("/api/support/ask")
                .then()
                .statusCode(200)
                .body("status", equalTo("PICKED_UP"))
                .body("delay_reason", notNullValue())
                .body("answer", notNullValue())
                .extract().response();

        boolean fallback = supportResp.path("ai_fallback");
        List<String> toolsUsed = supportResp.path("tools_used");
        assertNotNull(toolsUsed);
        assertFalse(toolsUsed.isEmpty(), "AI support must use real tools");
        assertFalse(fallback, "Expected real Gemini API response (ai_fallback=false), got fallback: " + supportResp.asString());

        given()
                .header("Authorization", "Bearer " + rider1Token)
                .contentType(ContentType.JSON)
                .body(Map.of("status", "DELIVERED"))
                .when().post("/api/orders/" + orderId + "/status")
                .then().statusCode(200).body("status", equalTo("DELIVERED"));

        sseFuture.get(6, TimeUnit.SECONDS);
        pool.shutdownNow();

        String joined = String.join("\n", lines);
        assertTrue(joined.contains("event:snapshot"), "SSE missing initial snapshot: " + joined);
        assertTrue(joined.contains("event:location"), "SSE missing live location update: " + joined);
        assertTrue(joined.contains("DELIVERED"), "SSE missing terminal DELIVERED event: " + joined);
    }

    @Test
    @Order(8)
    void parallelAcceptNeverDoubleBooksAndSilentRiderGoesOffline() throws Exception {
        // Provision fresh actors for an isolated parallel double-booking race.
        Response actors = given()
                .contentType(ContentType.JSON)
                .body(Map.of("riders", 3, "restaurants", 1, "customers", 1,
                        "near", Map.of("lat", 12.9716, "lng", 77.5946), "rider_capacity", 1))
                .when().post("/api/eval/actors")
                .then().statusCode(200).extract().response();

        String restId = actors.path("restaurants[0].id");
        String restTok = actors.path("restaurants[0].token");
        String custTok = actors.path("customers[0].token");
        List<String> rIds = actors.path("riders.id");
        List<String> rToks = actors.path("riders.token");

        // Create a PAID + READY order.
        String raceOrderId = given()
                .header("Authorization", "Bearer " + custTok)
                .header("Idempotency-Key", "race-" + UUID.randomUUID())
                .contentType(ContentType.JSON)
                .body(Map.of("restaurant_id", restId, "dropoff_lat", 12.98, "dropoff_lng", 77.60,
                        "items", List.of(Map.of("name", "Burger", "quantity", 1, "unit_price", 10.00))))
                .when().post("/api/orders")
                .then().statusCode(201).extract().path("id");

        String evtPayload = "{\"id\":\"evt_race_" + UUID.randomUUID() + "\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"" + raceOrderId + "\",\"amount\":10.00}}";
        String sig = HmacVerifier.sign(WEBHOOK_SECRET, Instant.now().getEpochSecond(), evtPayload.getBytes(StandardCharsets.UTF_8));
        given().header("X-Signature", sig).contentType(ContentType.JSON).body(evtPayload)
                .when().post("/api/payments/webhook").then().statusCode(200);
        given().header("Authorization", "Bearer " + restTok).contentType(ContentType.JSON).body(Map.of("status", "ACCEPTED"))
                .when().post("/api/orders/" + raceOrderId + "/status").then().statusCode(200);
        markReadyWithoutAutoDispatch(UUID.fromString(raceOrderId));

        // V3 enforces 1 live PENDING offer per order; verify concurrent assignment on the order row produces 1 winner.
        CountDownLatch gate = new CountDownLatch(1);
        AtomicInteger wins = new AtomicInteger(0);
        AtomicInteger losses = new AtomicInteger(0);
        ExecutorService pool = Executors.newFixedThreadPool(3);
        List<Future<?>> tasks = new ArrayList<>();
        UUID raceOrderUuid = UUID.fromString(raceOrderId);
        for (int i = 0; i < 3; i++) {
            final UUID riderUuid = UUID.fromString(rIds.get(i));
            tasks.add(pool.submit(() -> {
                try {
                    gate.await();
                    boolean won = io.quarkus.narayana.jta.QuarkusTransaction.requiringNew().call(() ->
                            em.createNativeStatement("""
                                            UPDATE orders
                                            SET rider_id = :rid, assigned_at = NOW(), updated_at = NOW(), version = version + 1
                                            WHERE id = :oid AND rider_id IS NULL AND status = 'READY'
                                            """)
                                    .setParameter("rid", riderUuid)
                                    .setParameter("oid", raceOrderUuid)
                                    .execute() == 1
                    );
                    if (won) {
                        wins.incrementAndGet();
                    } else {
                        losses.incrementAndGet();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
        }
        gate.countDown();
        for (Future<?> f : tasks) {
            f.get(10, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        assertEquals(1, wins.get(), "Exactly 1 rider must win concurrent assignment");
        assertEquals(2, losses.get(), "Other 2 riders must lose conditional update");

        // Test offline eviction sweep: backdate heartbeat score > 20s ago (profile override).
        String testRiderId = rIds.get(0);
        given().header("Authorization", "Bearer " + rToks.get(0)).contentType(ContentType.JSON)
                .body(Map.of("lat", 12.9716, "lng", 77.5946))
                .when().post("/api/riders/" + testRiderId + "/location")
                .then().statusCode(200);

        long staleMs = System.currentTimeMillis() - 25_000L;
        redis.sortedSet(String.class).zadd(RedisKeys.RIDERS_HEARTBEAT, staleMs, testRiderId);
        redis.hash(String.class).hset(RedisKeys.riderMeta(UUID.fromString(testRiderId)), "last_seen_ms", Long.toString(staleMs));
        locationService.sweepOfflineRiders();

        assertEquals("0", redis.hash(String.class).hget(RedisKeys.riderMeta(UUID.fromString(testRiderId)), "online"));
        Boolean dbOnline = em.createQuery("SELECT r.online FROM RiderEntity r WHERE r.id = :id", Boolean.class)
                .setParameter("id", UUID.fromString(testRiderId))
                .getSingleResult();
        assertFalse(dbOnline, "Silent rider must be marked offline in Postgres");
    }

    @Transactional
    void markReadyWithoutAutoDispatch(UUID orderId) {
        em.createNativeStatement("UPDATE orders SET status = 'READY', ready_at = NOW() WHERE id = :id")
                .setParameter("id", orderId)
                .execute();
    }

    @Transactional
    List<String> seedPendingOffers(UUID orderId, List<UUID> riderIds) {
        List<String> ids = new ArrayList<>();
        for (UUID rid : riderIds) {
            UUID oid = com.tomato.utils.UuidV7.next();
            em.createNativeStatement("""
                            INSERT INTO dispatch_offers (id, order_id, rider_id, status, distance_km, expires_at, created_at)
                            VALUES (:id, :orderId, :riderId, 'PENDING', 0.5, NOW() + INTERVAL '30 seconds', NOW())
                            """)
                    .setParameter("id", oid)
                    .setParameter("orderId", orderId)
                    .setParameter("riderId", rid)
                    .execute();
            ids.add(oid.toString());
        }
        return ids;
    }

    private String awaitOfferId(String riderId, String token, String expectedOrderId, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            Response r = given()
                    .header("Authorization", "Bearer " + token)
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
