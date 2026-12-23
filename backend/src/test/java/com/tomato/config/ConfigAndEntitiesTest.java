package com.tomato.config;

import com.tomato.entities.OrderStatus;
import io.smallrye.jwt.algorithm.SignatureAlgorithm;
import io.smallrye.jwt.auth.principal.JWTAuthContextInfo;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigAndEntitiesTest {

    @Test
    void redisKeysBuildExpectedFormats() {
        UUID orderId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        UUID offerId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();

        assertEquals("rider:meta:" + riderId, RedisKeys.riderMeta(riderId));
        assertEquals("dispatch:offer:" + offerId, RedisKeys.dispatchOffer(offerId));
        assertEquals("dispatch:tried:" + orderId, RedisKeys.dispatchTried(orderId));
        assertEquals("dispatch:assigned:" + orderId, RedisKeys.dispatchAssigned(orderId));
        assertEquals("rider:active_orders:" + riderId, RedisKeys.riderActiveOrders(riderId));
        assertEquals("rider:active_coords:" + riderId, RedisKeys.riderActiveCoords(riderId));
        assertEquals("idem:order:" + actorId + ":abc", RedisKeys.idempotencyOrder(actorId, "abc"));
        assertEquals("track:order:" + orderId, RedisKeys.trackChannel(orderId));
        assertEquals(offerId + ":" + orderId + ":" + riderId, RedisKeys.offerDeadlineMember(offerId, orderId, riderId));
    }

    @Test
    void reserveRiderOfferLuaChecksPendingCapacityAtomically() {
        String script = RedisScripts.RESERVE_RIDER_OFFER;
        assertTrue(script.contains("KEYS[6]"), "RESERVE_RIDER_OFFER must read rider:pending_offers as KEYS[6]");
        assertTrue(script.contains("ARGV[8]"), "RESERVE_RIDER_OFFER must accept offerId as ARGV[8]");
        assertTrue(script.contains("SCARD"), "RESERVE_RIDER_OFFER must count pending offers via SCARD");
        assertTrue(script.contains("(active + pending) >= cap"), "RESERVE_RIDER_OFFER must enforce active + pending < cap");
        assertTrue(script.contains("redis.call('SADD', KEYS[6], ARGV[8])"), "RESERVE_RIDER_OFFER must reserve offerId atomically");
    }

    @Test
    void jwtSecurityConfigValidatesSecretLengthAndBuildsContextInfo() {
        JwtSecurityConfig valid = new JwtSecurityConfig();
        valid.config = tomatoConfig("0123456789abcdef0123456789abcdef", "https://tomato.test");

        JWTAuthContextInfo info = valid.jwtAuthContextInfo();
        assertEquals("https://tomato.test", info.getIssuedBy());
        assertEquals(Set.of(SignatureAlgorithm.HS256), info.getSignatureAlgorithm());
        assertNotNull(info.getSecretVerificationKey());
        assertFalse(info.isRequireNamedPrincipal());

        JwtSecurityConfig tooShort = new JwtSecurityConfig();
        tooShort.config = tomatoConfig("too-short", "https://tomato.test");
        assertThrows(IllegalStateException.class, tooShort::signingKey);

        for (String bad : new String[]{"", "   ", "change-me-in-production-min-32-chars"}) {
            JwtSecurityConfig invalid = new JwtSecurityConfig();
            invalid.config = tomatoConfig(bad, "https://tomato.test");
            assertThrows(IllegalStateException.class, invalid::signingKey, "Expected rejection for: " + bad);
        }
    }

    @Test
    void jacksonConfigOmitsNullsAndIgnoresUnknownProperties() {
        JsonMapper.Builder builder = JsonMapper.builder();
        new JacksonConfig().customize(builder);
        JsonMapper mapper = builder.build();

        record Sample(String a, String b) {
        }
        String serialized = mapper.writeValueAsString(new Sample("hello", null));
        assertEquals("{\"a\":\"hello\"}", serialized);

        Sample parsed = mapper.readValue("{\"a\":\"hi\",\"extra\":123}", Sample.class);
        assertEquals("hi", parsed.a());
        assertEquals(null, parsed.b());
    }

    @Test
    void orderStatusIsTerminalOnlyForDeliveredAndCancelled() {
        assertFalse(OrderStatus.PLACED.isTerminal());
        assertFalse(OrderStatus.ACCEPTED.isTerminal());
        assertFalse(OrderStatus.READY.isTerminal());
        assertFalse(OrderStatus.PICKED_UP.isTerminal());
        assertTrue(OrderStatus.DELIVERED.isTerminal());
        assertTrue(OrderStatus.CANCELLED.isTerminal());
    }

    private static TomatoConfig tomatoConfig(String secret, String issuer) {
        return new TomatoConfig() {
            @Override
            public JwtConfig jwt() {
                return new JwtConfig() {
                    @Override public String secret() { return secret; }
                    @Override public String issuer() { return issuer; }
                    @Override public long ttlSeconds() { return 3600; }
                };
            }
            @Override public PaymentsConfig payments() { return null; }
            @Override public EvalConfig eval() { return null; }
            @Override public DispatchConfig dispatch() { return null; }
            @Override public BatchingConfig batching() { return null; }
            @Override public SurgeConfig surge() { return null; }
            @Override public RateLimitConfig rateLimit() { return null; }
            @Override public AiConfig ai() { return null; }
        };
    }
}
