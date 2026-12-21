package com.tomato.advice;

import com.tomato.dtos.ApiErrorResponse;
import io.quarkus.security.ForbiddenException;
import io.quarkus.security.UnauthorizedException;
import jakarta.persistence.NoResultException;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.PersistenceException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import tools.jackson.core.exc.StreamReadException;

import java.sql.SQLException;
import java.time.format.DateTimeParseException;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class ExceptionMappersTest {

    @Test
    void mapsApiExceptionConsistently() {
        Response r = new ApiExceptionMapper().toResponse(ApiException.conflict("PAYMENT_REQUIRED", "Pay first"));
        assertEquals(409, r.getStatus());
        ApiErrorResponse body = (ApiErrorResponse) r.getEntity();
        assertEquals("PAYMENT_REQUIRED", body.code());
        assertEquals("Pay first", body.message());
        assertNotNull(body.timestamp());
    }

    @Test
    void mapsSecurityAndWebExceptions() {
        assertEquals(401, new QuarkusUnauthorizedMapper().toResponse(new UnauthorizedException()).getStatus());
        assertEquals(403, new QuarkusForbiddenMapper().toResponse(new ForbiddenException()).getStatus());
        assertEquals(404, new WebApplicationExceptionMapper().toResponse(new NotFoundException("Missing")).getStatus());
    }

    @Test
    void mapsPersistenceAndOptimisticLockExceptions() {
        PersistenceExceptionMapper mapper = new PersistenceExceptionMapper();
        assertEquals(404, mapper.toResponse(new NoResultException()).getStatus());

        ConstraintViolationException cve = new ConstraintViolationException("dup", new SQLException("23505"), "uq_test");
        Response conflict = mapper.toResponse(new PersistenceException(cve));
        assertEquals(409, conflict.getStatus());
        assertEquals("CONSTRAINT_VIOLATION", ((ApiErrorResponse) conflict.getEntity()).code());

        assertEquals(409, new OptimisticLockExceptionMapper().toResponse(new OptimisticLockException()).getStatus());
    }

    @Test
    void mapsJacksonDateAndFallbackExceptions() {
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
        } finally {
            fallbackLogger.setLevel(previousLevel);
        }
    }
}
