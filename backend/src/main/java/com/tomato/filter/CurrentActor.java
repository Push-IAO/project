package com.tomato.filter;

import com.tomato.advice.ApiException;
import com.tomato.entities.Role;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.jwt.JsonWebToken;

import java.util.UUID;

/**
 * Typed view over the verified HS256 JWT for the current HTTP request.
 */
@RequestScoped
public class CurrentActor {

    @Inject
    SecurityIdentity identity;

    @Inject
    JsonWebToken jwt;

    public boolean isAuthenticated() {
        return identity != null && !identity.isAnonymous() && jwt != null && jwt.getSubject() != null;
    }

    public UUID actorId() {
        if (!isAuthenticated()) {
            throw ApiException.unauthorized("UNAUTHORIZED", "Valid Bearer token required");
        }
        String raw = jwt.getClaim("actor_id");
        if (raw == null || raw.isBlank()) {
            raw = jwt.getSubject();
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            throw ApiException.unauthorized("INVALID_TOKEN", "Token actor_id is not a valid UUID");
        }
    }

    public Role role() {
        if (!isAuthenticated()) {
            throw ApiException.unauthorized("UNAUTHORIZED", "Valid Bearer token required");
        }
        for (Role candidate : Role.values()) {
            if (identity.hasRole(candidate.name())) {
                return candidate;
            }
        }
        throw ApiException.forbidden("INVALID_ROLE", "Token does not contain a supported role");
    }

    public void requireSelfOrAdmin(UUID targetActorId) {
        Role role = role();
        if (role == Role.ADMIN) {
            return;
        }
        if (!actorId().equals(targetActorId)) {
            throw ApiException.forbidden("FORBIDDEN", "You do not have access to this resource");
        }
    }
}
