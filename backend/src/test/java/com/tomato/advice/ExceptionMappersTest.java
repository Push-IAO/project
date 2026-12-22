package com.tomato.advice;

import com.tomato.dtos.ApiErrorResponse;
import io.quarkus.security.ForbiddenException;
import io.quarkus.security.UnauthorizedException;
import jakarta.persistence.NoResultException;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.PersistenceException;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Path;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.NotAllowedException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.NotSupportedException;
import jakarta.ws.rs.ServerErrorException;
import jakarta.ws.rs.core.Response;
import org.hibernate.exception.LockAcquisitionException;
import org.junit.jupiter.api.Test;
import tools.jackson.core.exc.StreamReadException;

import java.lang.reflect.Proxy;
import java.sql.SQLException;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class ExceptionMappersTest {

    @Test
    void apiExceptionFactoriesAndErrorResponseBuilderWork() {
        assertEquals(400, ApiException.badRequest("BR", "bad").getStatus());
        assertEquals(401, ApiException.unauthorized("UA", "unauth").getStatus());
        assertEquals(403, ApiException.forbidden("FB", "forb").getStatus());
        assertEquals(404, ApiException.notFound("NF", "nf").getStatus());
        assertEquals(409, ApiException.conflict("CF", "conf").getStatus());
        assertEquals(503, ApiException.serviceUnavailable("SU", "down").getStatus());

        ApiException withDetails = new ApiException(422, "UNPROC", "bad fields", List.of("a: req"));
        assertEquals(List.of("a: req"), withDetails.getDetails());

        Response r1 = ErrorResponseBuilder.build(400, "CODE", "msg");
        ApiErrorResponse b1 = (ApiErrorResponse) r1.getEntity();
        assertNull(b1.details());
        assertEquals("CODE", b1.code());
        assertNotNull(b1.timestamp());

        Response r2 = new ApiExceptionMapper().toResponse(withDetails);
        assertEquals(422, r2.getStatus());
        assertEquals(List.of("a: req"), ((ApiErrorResponse) r2.getEntity()).details());
    }

    @Test
    void mapsConstraintViolationsSorted() {
        ConstraintViolation<?> v1 = mockViolation("items[0].quantity", "must be >= 1");
        ConstraintViolation<?> v2 = mockViolation("dropoff_lat", "must not be null");
        Response r = new ConstraintViolationExceptionMapper().toResponse(new ConstraintViolationException(Set.of(v1, v2)));
        assertEquals(400, r.getStatus());
        ApiErrorResponse body = (ApiErrorResponse) r.getEntity();
        assertEquals("VALIDATION_ERROR", body.code());
        assertEquals(List.of("dropoff_lat: must not be null", "items[0].quantity: must be >= 1"), body.details());
    }

    @Test
    void mapsSecurityAndAllWebApplicationStatuses() {
        assertEquals(401, new QuarkusUnauthorizedMapper().toResponse(new UnauthorizedException()).getStatus());
        assertEquals(403, new QuarkusForbiddenMapper().toResponse(new ForbiddenException()).getStatus());

        WebApplicationExceptionMapper mapper = new WebApplicationExceptionMapper();
        assertEquals("BAD_REQUEST", ((ApiErrorResponse) mapper.toResponse(new BadRequestException("oops")).getEntity()).code());
        assertEquals("INVALID_JSON", ((ApiErrorResponse) mapper.toResponse(new BadRequestException(new StreamReadException(null, "bad"))).getEntity()).code());
        assertEquals("UNAUTHORIZED", ((ApiErrorResponse) mapper.toResponse(new ClientErrorException(401)).getEntity()).code());
        assertEquals("FORBIDDEN", ((ApiErrorResponse) mapper.toResponse(new ClientErrorException(403)).getEntity()).code());
        assertEquals("NOT_FOUND", ((ApiErrorResponse) mapper.toResponse(new NotFoundException("Missing")).getEntity()).code());
        assertEquals("METHOD_NOT_ALLOWED", ((ApiErrorResponse) mapper.toResponse(new NotAllowedException("GET")).getEntity()).code());
        assertEquals("CONFLICT", ((ApiErrorResponse) mapper.toResponse(new ClientErrorException(409)).getEntity()).code());
        assertEquals("UNSUPPORTED_MEDIA_TYPE", ((ApiErrorResponse) mapper.toResponse(new NotSupportedException()).getEntity()).code());
        Response serverErr = mapper.toResponse(new ServerErrorException(502));
        assertEquals(502, serverErr.getStatus());
        assertEquals("HTTP_ERROR", ((ApiErrorResponse) serverErr.getEntity()).code());
        Response blankMsg = mapper.toResponse(new ClientErrorException("", 404));
        assertEquals("NOT_FOUND", ((ApiErrorResponse) blankMsg.getEntity()).message());
    }

    @Test
    void mapsPersistenceDeadlockConstraintAndGenericErrors() {
        PersistenceExceptionMapper mapper = new PersistenceExceptionMapper();
        assertEquals(404, mapper.toResponse(new NoResultException()).getStatus());

        var cve = new org.hibernate.exception.ConstraintViolationException("dup", new SQLException("23505"), "uq_test");
        Response conflict = mapper.toResponse(new PersistenceException(cve));
        assertEquals(409, conflict.getStatus());
        assertEquals("CONSTRAINT_VIOLATION", ((ApiErrorResponse) conflict.getEntity()).code());

        LockAcquisitionException lockEx = new LockAcquisitionException("deadlock", new SQLException("dl", "40P01"));
        assertEquals("CONCURRENT_MODIFICATION", ((ApiErrorResponse) mapper.toResponse(new PersistenceException(lockEx)).getEntity()).code());

        assertEquals("CONCURRENT_MODIFICATION",
                ((ApiErrorResponse) mapper.toResponse(new PersistenceException(new SQLException("ser", "40001"))).getEntity()).code());
        assertEquals("CONCURRENT_MODIFICATION",
                ((ApiErrorResponse) mapper.toResponse(new PersistenceException(new SQLException("dl", "40P01"))).getEntity()).code());

        assertEquals(409, new OptimisticLockExceptionMapper().toResponse(new OptimisticLockException()).getStatus());

        Logger dbLogger = Logger.getLogger(PersistenceExceptionMapper.class.getName());
        Level prev = dbLogger.getLevel();
        dbLogger.setLevel(Level.OFF);
        try {
            Response generic = mapper.toResponse(new PersistenceException("boom"));
            assertEquals(500, generic.getStatus());
            assertEquals("DATABASE_ERROR", ((ApiErrorResponse) generic.getEntity()).code());
        } finally {
            dbLogger.setLevel(prev);
        }
    }

    @Test
    void mapsJacksonDateRedisAndFallbackExceptions() {
        Response jsonErr = new JacksonExceptionMapper().toResponse(new StreamReadException(null, "bad json"));
        assertEquals(400, jsonErr.getStatus());
        assertEquals("INVALID_JSON", ((ApiErrorResponse) jsonErr.getEntity()).code());

        FallbackExceptionMapper fallback = new FallbackExceptionMapper();
        assertEquals(400, fallback.toResponse(new DateTimeParseException("bad", "xyz", 0)).getStatus());
        assertEquals(400, fallback.toResponse(new IllegalArgumentException("bad arg")).getStatus());

        Logger fallbackLogger = Logger.getLogger(FallbackExceptionMapper.class.getName());
        Level previousLevel = fallbackLogger.getLevel();
        fallbackLogger.setLevel(Level.OFF);
        try {
            Response err = fallback.toResponse(new RuntimeException("secret stack"));
            assertEquals(500, err.getStatus());
            ApiErrorResponse body = (ApiErrorResponse) err.getEntity();
            assertEquals("INTERNAL_ERROR", body.code());
            assertEquals("An unexpected error occurred", body.message());

            Throwable redisCause = new io.vertx.redis.TestRedisException("conn refused");
            Response redisErr = fallback.toResponse(redisCause);
            assertEquals(503, redisErr.getStatus());
            assertEquals("REDIS_UNAVAILABLE", ((ApiErrorResponse) redisErr.getEntity()).code());

            SQLException dnsErr = new SQLException("The connection attempt failed.", "08001");
            Response dbDns = fallback.toResponse(new RuntimeException("tx commit failed", dnsErr));
            assertEquals(503, dbDns.getStatus());
            assertEquals("DB_UNAVAILABLE", ((ApiErrorResponse) dbDns.getEntity()).code());
            assertEquals("1", dbDns.getHeaderString("Retry-After"));

            PersistenceExceptionMapper dbMapper = new PersistenceExceptionMapper();
            SQLException ioErr = new SQLException("An I/O error occurred while sending to the backend.", "08006");
            Response dbIo = dbMapper.toResponse(new jakarta.persistence.PersistenceException("batch failed", ioErr));
            assertEquals(503, dbIo.getStatus());
            assertEquals("DB_UNAVAILABLE", ((ApiErrorResponse) dbIo.getEntity()).code());
            assertEquals("1", dbIo.getHeaderString("Retry-After"));
        } finally {
            fallbackLogger.setLevel(previousLevel);
        }
    }

    @SuppressWarnings("unchecked")
    private static ConstraintViolation<?> mockViolation(String path, String message) {
        Path p = (Path) Proxy.newProxyInstance(
                Path.class.getClassLoader(),
                new Class<?>[]{Path.class},
                (proxy, method, args) -> "toString".equals(method.getName()) ? path : null
        );
        return (ConstraintViolation<?>) Proxy.newProxyInstance(
                ConstraintViolation.class.getClassLoader(),
                new Class<?>[]{ConstraintViolation.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getPropertyPath" -> p;
                    case "getMessage" -> message;
                    case "equals" -> proxy == (args != null && args.length == 1 ? args[0] : null);
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> path + ": " + message;
                    default -> null;
                }
        );
    }
}
