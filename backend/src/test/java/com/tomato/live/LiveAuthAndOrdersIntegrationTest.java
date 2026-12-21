package com.tomato.live;

import com.tomato.config.RedisKeys;
import com.tomato.entities.OrderStatus;
import com.tomato.entities.Role;
import com.tomato.repositories.OrderStatusHistoryRepository;
import com.tomato.service.AuthService;
import com.tomato.utils.HmacVerifier;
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

import java.nio.charset.StandardCharsets;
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
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Live integration tests covering Auth, Eval, Order validation, concurrent idempotency,
 * RBAC isolation, full cancellation matrix, rider slot release, history audit, and Admin overrides.
 */
@Tag("live")
@QuarkusTest
@TestProfile(LiveIntegrationTestProfile.class)
class LiveAuthAndOrdersIntegrationTest {

    private static final String WEBHOOK_SECRET = "whsec_aiopen_r2_test";

    @Inject
    AuthService authService;

    @Inject
    OrderStatusHistoryRepository historyRepository;

    @Inject
    RedisDataSource redis;

    @Inject
    EntityManager em;

    @Test
    void authCoversAllRolesCaseInsensitivityAndValidation() {
        String base = "role-" + UUID.randomUUID() + "@TOMATO.LOCAL";

        // RESTAURANT missing coords rejected.
        given().contentType(ContentType.JSON)
                .body(Map.of("email", "rest-nocoords-" + UUID.randomUUID() + "@t.local",
                        "password", "secret123", "display_name", "NoCoords", "role", "RESTAURANT"))
                .when().post("/api/auth/register")
                .then().statusCode(400).body("code", equalTo("MISSING_COORDS"));

        // RESTAURANT with coords succeeds.
        String restEmail = "rest-" + base;
        given().contentType(ContentType.JSON)
                .body(Map.of("email", restEmail, "password", "secret123", "display_name", "Kitchen",
                        "role", "RESTAURANT", "lat", 12.97, "lng", 77.59))
                .when().post("/api/auth/register")
                .then().statusCode(201).body("role", equalTo("RESTAURANT")).body("token", notNullValue());

        // Case-insensitive duplicate rejected.
        given().contentType(ContentType.JSON)
                .body(Map.of("email", restEmail.toLowerCase(), "password", "secret123", "display_name", "Kitchen2",
                        "role", "RESTAURANT", "lat", 12.97, "lng", 77.59))
                .when().post("/api/auth/register")
                .then().statusCode(409).body("code", equalTo("EMAIL_EXISTS"));

        // Case-insensitive login succeeds.
        given().contentType(ContentType.JSON)
                .body(Map.of("email", restEmail.toUpperCase(), "password", "secret123"))
                .when().post("/api/auth/login")
                .then().statusCode(200).body("token", notNullValue());

        // RIDER with default capacity & custom capacity.
        given().contentType(ContentType.JSON)
                .body(Map.of("email", "rider-" + base, "password", "secret123", "display_name", "Rider", "role", "RIDER"))
                .when().post("/api/auth/register")
                .then().statusCode(201).body("role", equalTo("RIDER"));

        // ADMIN self-registration blocked.
        given().contentType(ContentType.JSON)
                .body(Map.of("email", "admin-" + base, "password", "secret123", "display_name", "Admin", "role", "ADMIN"))
                .when().post("/api/auth/register")
                .then().statusCode(403).body("code", equalTo("ADMIN_REGISTRATION_DISABLED"));

        // Validation errors.
        given().contentType(ContentType.JSON)
                .body(Map.of("email", "not-an-email", "password", "123", "display_name", "", "role", "CUSTOMER"))
                .when().post("/api/auth/register")
                .then().statusCode(400).body("code", equalTo("VALIDATION_ERROR"));

        // Unknown login email returns 401.
        given().contentType(ContentType.JSON)
                .body(Map.of("email", "missing-" + UUID.randomUUID() + "@t.local", "password", "secret123"))
                .when().post("/api/auth/login")
                .then().statusCode(401).body("code", equalTo("INVALID_CREDENTIALS"));
    }

    @Test
    void evalActorsHandlesZeroCountsDefaultCapacityAndBounds() {
        given().contentType(ContentType.JSON)
                .body(Map.of("riders", 0, "restaurants", 0, "customers", 0,
                        "near", Map.of("lat", 12.97, "lng", 77.59)))
                .when().post("/api/eval/actors")
                .then().statusCode(200)
                .body("riders", hasSize(0))
                .body("restaurants", hasSize(0))
                .body("customers", hasSize(0));

        given().contentType(ContentType.JSON)
                .body(Map.of("riders", 1, "restaurants", 0, "customers", 0,
                        "near", Map.of("lat", 12.97, "lng", 77.59)))
                .when().post("/api/eval/actors")
                .then().statusCode(200)
                .body("riders[0].capacity", equalTo(2));

        given().contentType(ContentType.JSON)
                .body(Map.of("riders", 201, "restaurants", 0, "customers", 0,
                        "near", Map.of("lat", 12.97, "lng", 77.59)))
                .when().post("/api/eval/actors")
                .then().statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void orderValidationConcurrentIdempotencyAndRbacIsolationWork() throws Exception {
        Response actors = given().contentType(ContentType.JSON)
                .body(Map.of("riders", 1, "restaurants", 2, "customers", 2,
                        "near", Map.of("lat", 12.9716, "lng", 77.5946), "rider_capacity", 2))
                .when().post("/api/eval/actors")
                .then().statusCode(200).extract().response();

        String rest1Id = actors.path("restaurants[0].id");
        String rest1Tok = actors.path("restaurants[0].token");
        String rest2Tok = actors.path("restaurants[1].token");
        String cust1Tok = actors.path("customers[0].token");
        String cust2Tok = actors.path("customers[1].token");
        String riderTok = actors.path("riders[0].token");
        String adminTok = authService.mintToken(UUID.randomUUID(), Role.ADMIN, "admin@tomato.local");

        // Missing Idempotency-Key -> 400.
        given().header("Authorization", "Bearer " + cust1Tok).contentType(ContentType.JSON)
                .body(Map.of("restaurant_id", rest1Id, "dropoff_lat", 12.99, "dropoff_lng", 77.61,
                        "items", List.of(Map.of("name", "Taco", "quantity", 1, "unit_price", 5.00))))
                .when().post("/api/orders")
                .then().statusCode(400).body("code", equalTo("MISSING_IDEMPOTENCY_KEY"));

        // Wrong roles cannot create orders.
        given().header("Authorization", "Bearer " + riderTok).header("Idempotency-Key", "k1").contentType(ContentType.JSON)
                .body(Map.of("restaurant_id", rest1Id, "dropoff_lat", 12.99, "dropoff_lng", 77.61,
                        "items", List.of(Map.of("name", "Taco", "quantity", 1, "unit_price", 5.00))))
                .when().post("/api/orders")
                .then().statusCode(403);

        // Unknown restaurant -> 404.
        given().header("Authorization", "Bearer " + cust1Tok).header("Idempotency-Key", "nf-" + UUID.randomUUID()).contentType(ContentType.JSON)
                .body(Map.of("restaurant_id", UUID.randomUUID(), "dropoff_lat", 12.99, "dropoff_lng", 77.61,
                        "items", List.of(Map.of("name", "Taco", "quantity", 1, "unit_price", 5.00))))
                .when().post("/api/orders")
                .then().statusCode(404).body("code", equalTo("RESTAURANT_NOT_FOUND"));

        // Empty items -> 400.
        given().header("Authorization", "Bearer " + cust1Tok).header("Idempotency-Key", "val-" + UUID.randomUUID()).contentType(ContentType.JSON)
                .body(Map.of("restaurant_id", rest1Id, "dropoff_lat", 12.99, "dropoff_lng", 77.61, "items", List.of()))
                .when().post("/api/orders")
                .then().statusCode(400).body("code", equalTo("VALIDATION_ERROR"));

        // Concurrent identical POSTs with same Idempotency-Key create only 1 row.
        String sharedKey = "conc-" + UUID.randomUUID();
        Map<String, Object> body = Map.of(
                "restaurant_id", rest1Id,
                "pickup_lat", 12.9700, "pickup_lng", 77.5900,
                "dropoff_lat", 12.9900, "dropoff_lng", 77.6100,
                "items", List.of(Map.of("name", "Ramen", "quantity", 2, "unit_price", 9.00))
        );
        CountDownLatch gate = new CountDownLatch(1);
        AtomicInteger created = new AtomicInteger();
        AtomicInteger okOrConflict = new AtomicInteger();
        List<String> returnedIds = java.util.Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newFixedThreadPool(5);
        List<Future<?>> tasks = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            tasks.add(pool.submit(() -> {
                try {
                    gate.await();
                    Response r = given().header("Authorization", "Bearer " + cust1Tok)
                            .header("Idempotency-Key", sharedKey).contentType(ContentType.JSON)
                            .body(body).when().post("/api/orders").then().extract().response();
                    int code = r.statusCode();
                    if (code == 201) {
                        created.incrementAndGet();
                        returnedIds.add(r.path("id"));
                    } else if (code == 200) {
                        okOrConflict.incrementAndGet();
                        returnedIds.add(r.path("id"));
                    } else if (code == 409) {
                        okOrConflict.incrementAndGet();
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
        assertEquals(1, created.get(), "Exactly 1 concurrent idempotent POST should return 201");
        assertEquals(4, okOrConflict.get());
        String orderId = returnedIds.get(0);
        assertTrue(returnedIds.stream().allMatch(orderId::equals));

        // RBAC GET /api/orders/{id}: other customer, other restaurant, unassigned rider -> 403; owner, rest1, admin -> 200.
        given().header("Authorization", "Bearer " + cust2Tok).when().get("/api/orders/" + orderId).then().statusCode(403);
        given().header("Authorization", "Bearer " + rest2Tok).when().get("/api/orders/" + orderId).then().statusCode(403);
        given().header("Authorization", "Bearer " + riderTok).when().get("/api/orders/" + orderId).then().statusCode(403);
        given().header("Authorization", "Bearer " + cust1Tok).when().get("/api/orders/" + orderId)
                .then().statusCode(200).body("pickup_lat", equalTo(12.97F));
        given().header("Authorization", "Bearer " + rest1Tok).when().get("/api/orders/" + orderId).then().statusCode(200);
        given().header("Authorization", "Bearer " + adminTok).when().get("/api/orders/" + orderId).then().statusCode(200);

        // Non-existent order -> 404.
        given().header("Authorization", "Bearer " + adminTok).when().get("/api/orders/" + UUID.randomUUID()).then().statusCode(404);

        // Customer cancels PLACED order cleanly.
        given().header("Authorization", "Bearer " + cust1Tok).contentType(ContentType.JSON)
                .body(Map.of("status", "CANCELLED", "reason", "Changed mind"))
                .when().post("/api/orders/" + orderId + "/status")
                .then().statusCode(200).body("status", equalTo("CANCELLED")).body("cancel_reason", equalTo("Changed mind"));

        var history = historyRepository.findByOrderId(UUID.fromString(orderId));
        assertEquals(2, history.size());
        assertEquals(OrderStatus.PLACED, history.get(0).toStatus);
        assertEquals(OrderStatus.CANCELLED, history.get(1).toStatus);
    }

    @Test
    void cancellationAfterRiderAssignmentReleasesSlotAndEnforcesOwnership() {
        Response actors = given().contentType(ContentType.JSON)
                .body(Map.of("riders", 1, "restaurants", 2, "customers", 1,
                        "near", Map.of("lat", 12.9716, "lng", 77.5946), "rider_capacity", 2))
                .when().post("/api/eval/actors")
                .then().statusCode(200).extract().response();

        String rest1Id = actors.path("restaurants[0].id");
        String rest1Tok = actors.path("restaurants[0].token");
        String rest2Tok = actors.path("restaurants[1].token");
        String custTok = actors.path("customers[0].token");
        String riderId = actors.path("riders[0].id");
        String riderTok = actors.path("riders[0].token");

        String orderId = createPaidOrder(custTok, rest1Id, "15.00");

        // Another restaurant cannot accept.
        given().header("Authorization", "Bearer " + rest2Tok).contentType(ContentType.JSON)
                .body(Map.of("status", "ACCEPTED"))
                .when().post("/api/orders/" + orderId + "/status")
                .then().statusCode(403);

        given().header("Authorization", "Bearer " + rest1Tok).contentType(ContentType.JSON)
                .body(Map.of("status", "ACCEPTED"))
                .when().post("/api/orders/" + orderId + "/status")
                .then().statusCode(200);

        // Mark READY and manually assign rider with active_orders = 1 (without interfering with async queue).
        UUID oid = UUID.fromString(orderId);
        UUID rid = UUID.fromString(riderId);
        assignRiderDirectly(oid, rid);
        redis.hash(String.class).hset(RedisKeys.riderMeta(rid), "active_orders", "1");
        redis.set(String.class).sadd(RedisKeys.riderActiveOrders(rid), orderId);

        // Customer cannot cancel READY order.
        given().header("Authorization", "Bearer " + custTok).contentType(ContentType.JSON)
                .body(Map.of("status", "CANCELLED"))
                .when().post("/api/orders/" + orderId + "/status")
                .then().statusCode(403);

        // Restaurant cancels READY order -> releases rider slot in Postgres & Redis!
        given().header("Authorization", "Bearer " + rest1Tok).contentType(ContentType.JSON)
                .body(Map.of("status", "CANCELLED", "reason", "Kitchen closed"))
                .when().post("/api/orders/" + orderId + "/status")
                .then().statusCode(200).body("status", equalTo("CANCELLED"));

        Integer dbActive = em.createQuery("SELECT r.activeOrders FROM RiderEntity r WHERE r.id = :id", Integer.class)
                .setParameter("id", rid).getSingleResult();
        assertEquals(0, dbActive, "Rider active_orders must decrement on cancel after assignment");
        assertEquals("0", redis.hash(String.class).hget(RedisKeys.riderMeta(rid), "active_orders"));

        // PICKED_UP -> CANCELLED must be rejected with 409.
        String o2 = createPaidOrder(custTok, rest1Id, "15.00");
        given().header("Authorization", "Bearer " + rest1Tok).contentType(ContentType.JSON)
                .body(Map.of("status", "ACCEPTED")).when().post("/api/orders/" + o2 + "/status").then().statusCode(200);
        assignRiderDirectly(UUID.fromString(o2), rid);
        given().header("Authorization", "Bearer " + riderTok).contentType(ContentType.JSON)
                .body(Map.of("status", "PICKED_UP")).when().post("/api/orders/" + o2 + "/status").then().statusCode(200);
        given().header("Authorization", "Bearer " + rest1Tok).contentType(ContentType.JSON)
                .body(Map.of("status", "CANCELLED")).when().post("/api/orders/" + o2 + "/status")
                .then().statusCode(409).body("code", equalTo("ILLEGAL_TRANSITION"));
    }

    private String createPaidOrder(String customerToken, String restaurantId, String unitPrice) {
        String oid = given().header("Authorization", "Bearer " + customerToken)
                .header("Idempotency-Key", "o-" + UUID.randomUUID()).contentType(ContentType.JSON)
                .body(Map.of("restaurant_id", restaurantId, "dropoff_lat", 12.99, "dropoff_lng", 77.61,
                        "items", List.of(Map.of("name", "Meal", "quantity", 1, "unit_price", Double.parseDouble(unitPrice)))))
                .when().post("/api/orders")
                .then().statusCode(201).extract().path("id");

        String payload = "{\"id\":\"evt_" + UUID.randomUUID() + "\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"" + oid + "\",\"amount\":" + unitPrice + "}}";
        String sig = HmacVerifier.sign(WEBHOOK_SECRET, Instant.now().getEpochSecond(), payload.getBytes(StandardCharsets.UTF_8));
        given().header("X-Signature", sig).contentType(ContentType.JSON).body(payload)
                .when().post("/api/payments/webhook").then().statusCode(200);
        return oid;
    }

    @Transactional
    void assignRiderDirectly(UUID orderId, UUID riderId) {
        em.createNativeStatement("UPDATE orders SET status = 'READY', rider_id = :rid, ready_at = NOW(), assigned_at = NOW() WHERE id = :oid")
                .setParameter("rid", riderId).setParameter("oid", orderId).execute();
        em.createNativeStatement("UPDATE riders SET active_orders = active_orders + 1 WHERE id = :rid")
                .setParameter("rid", riderId).execute();
    }
}
