package com.tomato.filter;

import com.tomato.advice.ApiException;
import com.tomato.entities.Role;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.UriInfo;
import org.eclipse.microprofile.jwt.JsonWebToken;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FiltersTest {

    @Test
    void requestCorrelationFilterGeneratesPropagatesAndCleansUp() {
        assertEquals("unknown", RequestCorrelationFilter.currentRequestId());
        RequestCorrelationFilter filter = new RequestCorrelationFilter();

        Map<String, Object> props = new HashMap<>();
        MultivaluedMap<String, Object> respHeaders = new MultivaluedHashMap<>();
        ContainerRequestContext req = reqContext(new MultivaluedHashMap<>(), props, "/api/orders");
        ContainerResponseContext resp = respContext(respHeaders, MediaType.APPLICATION_JSON_TYPE, 200);

        filter.filter(req);
        String generated = RequestCorrelationFilter.currentRequestId();
        assertNotEquals("unknown", generated);
        assertDoesNotThrow(() -> UUID.fromString(generated));

        filter.filter(req, resp);
        assertEquals(generated, respHeaders.getFirst(RequestCorrelationFilter.REQUEST_ID_HEADER));
        assertEquals("unknown", RequestCorrelationFilter.currentRequestId());

        // Preserves caller-supplied X-Request-Id
        MultivaluedMap<String, String> reqHeaders = new MultivaluedHashMap<>();
        reqHeaders.putSingle(RequestCorrelationFilter.REQUEST_ID_HEADER, "caller-req-123");
        props.clear();
        respHeaders.clear();
        req = reqContext(reqHeaders, props, "/api/orders");
        filter.filter(req);
        assertEquals("caller-req-123", RequestCorrelationFilter.currentRequestId());
        filter.filter(req, resp);
        assertEquals("caller-req-123", respHeaders.getFirst(RequestCorrelationFilter.REQUEST_ID_HEADER));
    }

    @Test
    void securityHeadersFilterDifferentiatesJsonAndSse() {
        SecurityHeadersFilter filter = new SecurityHeadersFilter();
        MultivaluedMap<String, Object> jsonHeaders = new MultivaluedHashMap<>();
        filter.filter(null, respContext(jsonHeaders, MediaType.APPLICATION_JSON_TYPE, 200));
        assertEquals("nosniff", jsonHeaders.getFirst("X-Content-Type-Options"));
        assertEquals("no-store", jsonHeaders.getFirst("Cache-Control"));

        MultivaluedMap<String, Object> sseHeaders = new MultivaluedHashMap<>();
        filter.filter(null, respContext(sseHeaders, MediaType.SERVER_SENT_EVENTS_TYPE, 200));
        assertEquals("nosniff", sseHeaders.getFirst("X-Content-Type-Options"));
        assertEquals("no-cache", sseHeaders.getFirst("Cache-Control"));
        assertEquals("no", sseHeaders.getFirst("X-Accel-Buffering"));
    }

    @Test
    void currentActorHandlesAuthRolesAndSelfChecks() {
        CurrentActor anon = new CurrentActor();
        anon.identity = identity(true, Set.of());
        anon.jwt = jwt(null, null);
        assertFalse(anon.isAuthenticated());
        assertEquals(401, assertThrows(ApiException.class, anon::actorId).getStatus());
        assertEquals(401, assertThrows(ApiException.class, anon::role).getStatus());

        UUID id = UUID.randomUUID();
        CurrentActor rider = new CurrentActor();
        rider.identity = identity(false, Set.of("RIDER"));
        rider.jwt = jwt(id.toString(), id.toString());
        assertTrue(rider.isAuthenticated());
        assertEquals(id, rider.actorId());
        assertEquals(Role.RIDER, rider.role());
        assertDoesNotThrow(() -> rider.requireSelfOrAdmin(id));
        assertEquals(403, assertThrows(ApiException.class, () -> rider.requireSelfOrAdmin(UUID.randomUUID())).getStatus());

        // Falls back to subject when actor_id claim is blank.
        CurrentActor fallbackSub = new CurrentActor();
        fallbackSub.identity = identity(false, Set.of("CUSTOMER"));
        fallbackSub.jwt = jwt(id.toString(), " ");
        assertEquals(id, fallbackSub.actorId());
        assertEquals(Role.CUSTOMER, fallbackSub.role());

        // Bad UUID in token returns 401.
        CurrentActor badUuid = new CurrentActor();
        badUuid.identity = identity(false, Set.of("RIDER"));
        badUuid.jwt = jwt("not-a-uuid", "not-a-uuid");
        assertEquals(401, assertThrows(ApiException.class, badUuid::actorId).getStatus());

        // Missing role returns 403.
        CurrentActor noRole = new CurrentActor();
        noRole.identity = identity(false, Set.of("UNKNOWN"));
        noRole.jwt = jwt(id.toString(), id.toString());
        assertEquals(403, assertThrows(ApiException.class, noRole::role).getStatus());

        // Admin passes requireSelfOrAdmin for any UUID.
        CurrentActor admin = new CurrentActor();
        admin.identity = identity(false, Set.of("ADMIN"));
        admin.jwt = jwt(id.toString(), id.toString());
        assertDoesNotThrow(() -> admin.requireSelfOrAdmin(UUID.randomUUID()));
    }

    private static SecurityIdentity identity(boolean anonymous, Set<String> roles) {
        return (SecurityIdentity) Proxy.newProxyInstance(
                SecurityIdentity.class.getClassLoader(),
                new Class<?>[]{SecurityIdentity.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isAnonymous" -> anonymous;
                    case "hasRole" -> args != null && args.length == 1 && roles.contains(String.valueOf(args[0]));
                    default -> null;
                }
        );
    }

    private static JsonWebToken jwt(String subject, String actorIdClaim) {
        return (JsonWebToken) Proxy.newProxyInstance(
                JsonWebToken.class.getClassLoader(),
                new Class<?>[]{JsonWebToken.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getSubject" -> subject;
                    case "getClaim" -> (args != null && "actor_id".equals(args[0])) ? actorIdClaim : null;
                    default -> null;
                }
        );
    }

    private static ContainerRequestContext reqContext(
            MultivaluedMap<String, String> headers, Map<String, Object> props, String path
    ) {
        UriInfo uriInfo = (UriInfo) Proxy.newProxyInstance(
                UriInfo.class.getClassLoader(),
                new Class<?>[]{UriInfo.class},
                (proxy, method, args) -> "getPath".equals(method.getName()) ? path : null
        );
        return (ContainerRequestContext) Proxy.newProxyInstance(
                ContainerRequestContext.class.getClassLoader(),
                new Class<?>[]{ContainerRequestContext.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getHeaderString" -> headers.getFirst(String.valueOf(args[0]));
                    case "setProperty" -> { props.put(String.valueOf(args[0]), args[1]); yield null; }
                    case "getProperty" -> props.get(String.valueOf(args[0]));
                    case "getMethod" -> "GET";
                    case "getUriInfo" -> uriInfo;
                    default -> null;
                }
        );
    }

    private static ContainerResponseContext respContext(
            MultivaluedMap<String, Object> headers, MediaType mediaType, int status
    ) {
        return (ContainerResponseContext) Proxy.newProxyInstance(
                ContainerResponseContext.class.getClassLoader(),
                new Class<?>[]{ContainerResponseContext.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getHeaders" -> headers;
                    case "getMediaType" -> mediaType;
                    case "getStatus" -> status;
                    default -> null;
                }
        );
    }
}
