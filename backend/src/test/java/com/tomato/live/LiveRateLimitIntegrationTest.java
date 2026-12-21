package com.tomato.live;

import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

@Tag("live")
@QuarkusTest
@TestProfile(RateLimitTestProfile.class)
class LiveRateLimitIntegrationTest {

    @Inject
    RedisDataSource redis;

    @Test
    void enforcesAuthRateLimitWith429HeadersAndExemptsHealthAndWebhook() {
        String ip = "203.0.113." + (1 + (int) (Math.random() * 200));
        redis.key(String.class).del("rl:auth:ip:" + ip);

        Map<String, String> login = Map.of("email", "rl-" + UUID.randomUUID() + "@t.local", "password", "wrongpass");
        for (int i = 0; i < 3; i++) {
            given().header("X-Forwarded-For", ip).contentType(ContentType.JSON).body(login)
                    .when().post("/api/auth/login")
                    .then()
                    .statusCode(401)
                    .header("X-RateLimit-Limit", equalTo("3"))
                    .header("X-RateLimit-Remaining", equalTo(String.valueOf(2 - i)));
        }

        // 4th request exceeds auth-limit=3 -> 429 RATE_LIMITED with Retry-After header.
        given().header("X-Forwarded-For", ip).contentType(ContentType.JSON).body(login)
                .when().post("/api/auth/login")
                .then()
                .statusCode(429)
                .header("Retry-After", notNullValue())
                .header("X-RateLimit-Remaining", equalTo("0"))
                .body("code", equalTo("RATE_LIMITED"));

        // Exempt routes are unaffected.
        given().header("X-Forwarded-For", ip).when().get("/q/health/live").then().statusCode(200);
        given().header("X-Forwarded-For", ip).contentType(ContentType.JSON).body("{}")
                .when().post("/api/payments/webhook").then().statusCode(401);
    }
}
