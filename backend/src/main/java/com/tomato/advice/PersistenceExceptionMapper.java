package com.tomato.advice;

import com.tomato.filter.RequestCorrelationFilter;
import jakarta.persistence.NoResultException;
import jakarta.persistence.PersistenceException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;
import org.hibernate.exception.ConstraintViolationException;
import org.hibernate.exception.LockAcquisitionException;
import org.jboss.logging.Logger;

import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;

@Provider
public class PersistenceExceptionMapper implements ExceptionMapper<PersistenceException> {

    private static final Logger LOG = Logger.getLogger(PersistenceExceptionMapper.class);

    @Override
    public Response toResponse(PersistenceException e) {
        if (e instanceof NoResultException) {
            return ErrorResponseBuilder.build(404, "NOT_FOUND", "Requested record not found");
        }
        Response transientErr = mapTransientDbError(e);
        if (transientErr != null) {
            return transientErr;
        }
        Throwable cause = e;
        while (cause != null) {
            if (cause instanceof LockAcquisitionException) {
                return ErrorResponseBuilder.build(409, "CONCURRENT_MODIFICATION", "Resource was modified concurrently; please retry");
            }
            if (cause instanceof SQLException sqlEx) {
                String state = sqlEx.getSQLState();
                if ("40P01".equals(state) || "40001".equals(state)) {
                    return ErrorResponseBuilder.build(409, "CONCURRENT_MODIFICATION", "Resource was modified concurrently; please retry");
                }
            }
            if (cause instanceof ConstraintViolationException) {
                return ErrorResponseBuilder.build(409, "CONSTRAINT_VIOLATION", "Request conflicts with existing data constraints");
            }
            cause = cause.getCause();
        }
        LOG.errorf(e, "Database error [request_id=%s]", RequestCorrelationFilter.currentRequestId());
        return ErrorResponseBuilder.build(500, "DATABASE_ERROR", "A database error occurred");
    }

    static Response mapTransientDbError(Throwable e) {
        Throwable cause = e;
        while (cause != null) {
            if (cause instanceof SQLTransientConnectionException || isAcquisitionTimeout(cause)) {
                Response busy = ErrorResponseBuilder.build(503, "DB_BUSY", "Database pool is busy; please retry");
                busy.getHeaders().putSingle("Retry-After", "1");
                return busy;
            }
            if (cause instanceof SQLException sqlEx) {
                String state = sqlEx.getSQLState();
                if ("08001".equals(state) || "08003".equals(state) || "08006".equals(state)) {
                    LOG.warnf("Transient database connection failure (SQLState=%s) [request_id=%s]: %s",
                            state, RequestCorrelationFilter.currentRequestId(), sqlEx.getMessage());
                    Response unavailable = ErrorResponseBuilder.build(503, "DB_UNAVAILABLE", "Database connection temporarily unavailable; please retry");
                    unavailable.getHeaders().putSingle("Retry-After", "1");
                    return unavailable;
                }
            }
            cause = cause.getCause();
        }
        return null;
    }

    private static boolean isAcquisitionTimeout(Throwable t) {
        String msg = t.getMessage();
        return msg != null && msg.toLowerCase().contains("acquisition timeout");
    }
}
