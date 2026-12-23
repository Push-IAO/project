package com.tomato.config;

import io.smallrye.jwt.algorithm.SignatureAlgorithm;
import io.smallrye.jwt.auth.principal.JWTAuthContextInfo;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Alternative;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.interceptor.Interceptor;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/**
 * Configures SmallRye JWT verification with an HS256 symmetric key derived from tomato.jwt.secret,
 * avoiding static key files and keeping GraalVM native builds self-contained.
 */
@ApplicationScoped
public class JwtSecurityConfig {

    private static final int MIN_SECRET_BYTES = 32;
    private static final String LEGACY_PLACEHOLDER_SECRET = "change-me-in-production-min-32-chars";

    @Inject
    TomatoConfig config;

    public SecretKey signingKey() {
        String rawSecret = config.jwt().secret();
        if (rawSecret == null || rawSecret.isBlank()) {
            throw new IllegalStateException("JWT_SECRET (tomato.jwt.secret) must be explicitly configured in production");
        }
        if (LEGACY_PLACEHOLDER_SECRET.equals(rawSecret.trim())) {
            throw new IllegalStateException("JWT_SECRET (tomato.jwt.secret) must not use the public placeholder value");
        }
        byte[] keyBytes = rawSecret.getBytes(StandardCharsets.UTF_8);
        if (keyBytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("JWT_SECRET (tomato.jwt.secret) must be at least 32 bytes for HS256");
        }
        return new SecretKeySpec(keyBytes, "HmacSHA256");
    }

    @Produces
    @Alternative
    @Priority(Interceptor.Priority.APPLICATION)
    @ApplicationScoped
    public JWTAuthContextInfo jwtAuthContextInfo() {
        JWTAuthContextInfo info = new JWTAuthContextInfo();
        info.setSecretVerificationKey(signingKey());
        info.setIssuedBy(config.jwt().issuer());
        info.setSignatureAlgorithm(Set.of(SignatureAlgorithm.HS256));
        info.setRequireNamedPrincipal(false);
        return info;
    }
}
