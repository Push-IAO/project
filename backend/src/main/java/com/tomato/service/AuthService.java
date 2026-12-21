package com.tomato.service;

import com.tomato.advice.ApiException;
import com.tomato.config.JwtSecurityConfig;
import com.tomato.config.TomatoConfig;
import com.tomato.dtos.AuthDtos.AuthResponse;
import com.tomato.dtos.AuthDtos.LoginRequest;
import com.tomato.dtos.AuthDtos.RegisterRequest;
import com.tomato.entities.ActorEntity;
import com.tomato.entities.RestaurantEntity;
import com.tomato.entities.RiderEntity;
import com.tomato.entities.Role;
import com.tomato.repositories.ActorRepository;
import com.tomato.repositories.RestaurantRepository;
import com.tomato.repositories.RiderRepository;
import com.tomato.utils.UuidV7;
import io.quarkus.elytron.security.common.BcryptUtil;
import io.smallrye.jwt.algorithm.SignatureAlgorithm;
import io.smallrye.jwt.build.Jwt;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

import java.time.Instant;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;

@ApplicationScoped
public class AuthService {

    @Inject
    TomatoConfig config;

    @Inject
    JwtSecurityConfig jwtSecurityConfig;

    @Inject
    ActorRepository actorRepository;

    @Inject
    RestaurantRepository restaurantRepository;

    @Inject
    RiderRepository riderRepository;

    public String mintToken(UUID actorId, Role role, String subjectLabel) {
        long ttl = config.jwt().ttlSeconds();
        Instant now = Instant.now();
        return Jwt.issuer(config.jwt().issuer())
                .subject(actorId.toString())
                .upn(subjectLabel != null ? subjectLabel : actorId.toString())
                .groups(Set.of(role.name()))
                .claim("actor_id", actorId.toString())
                .issuedAt(now)
                .expiresAt(now.plusSeconds(ttl))
                .jws()
                .algorithm(SignatureAlgorithm.HS256)
                .sign(jwtSecurityConfig.signingKey());
    }

    @Transactional
    public AuthResponse register(RegisterRequest req) {
        if (actorRepository.existsByEmail(req.email())) {
            throw ApiException.conflict("EMAIL_EXISTS", "An account with this email already exists");
        }
        if (req.role() == Role.ADMIN) {
            throw ApiException.forbidden("ADMIN_REGISTRATION_DISABLED", "Admin accounts cannot be self-registered");
        }
        if (req.role() == Role.RESTAURANT && (req.lat() == null || req.lng() == null)) {
            throw ApiException.badRequest("MISSING_COORDS", "Restaurant registration requires lat and lng");
        }

        Instant now = Instant.now();
        UUID id = UuidV7.next();

        ActorEntity actor = new ActorEntity();
        actor.id = id;
        actor.email = req.email().trim().toLowerCase();
        char[] rawPassword = req.password().toCharArray();
        try {
            actor.passwordHash = BcryptUtil.bcryptHash(rawPassword);
        } finally {
            Arrays.fill(rawPassword, '\0');
        }
        actor.role = req.role();
        actor.displayName = req.display_name().trim();
        actor.createdAt = now;
        actorRepository.persist(actor);

        if (req.role() == Role.RESTAURANT) {
            RestaurantEntity restaurant = new RestaurantEntity();
            restaurant.id = id;
            restaurant.name = actor.displayName;
            restaurant.lat = req.lat();
            restaurant.lng = req.lng();
            restaurant.createdAt = now;
            restaurantRepository.persist(restaurant);
        } else if (req.role() == Role.RIDER) {
            RiderEntity rider = new RiderEntity();
            rider.id = id;
            rider.capacity = req.capacity() != null ? req.capacity() : 2;
            rider.activeOrders = 0;
            rider.online = false;
            rider.lastLat = req.lat();
            rider.lastLng = req.lng();
            riderRepository.persist(rider);
        }

        String token = mintToken(id, actor.role, actor.email);
        return new AuthResponse(id, actor.email, actor.displayName, actor.role, token, config.jwt().ttlSeconds());
    }

    public AuthResponse login(LoginRequest req) {
        ActorEntity actor = actorRepository.findByEmail(req.email().trim())
                .orElseThrow(() -> ApiException.unauthorized("INVALID_CREDENTIALS", "Invalid email or password"));
        if (actor.passwordHash == null) {
            throw ApiException.unauthorized("INVALID_CREDENTIALS", "Invalid email or password");
        }
        char[] rawPassword = req.password().toCharArray();
        boolean matches;
        try {
            matches = BcryptUtil.matches(rawPassword, actor.passwordHash);
        } finally {
            Arrays.fill(rawPassword, '\0');
        }
        if (!matches) {
            throw ApiException.unauthorized("INVALID_CREDENTIALS", "Invalid email or password");
        }
        String token = mintToken(actor.id, actor.role, actor.email);
        return new AuthResponse(actor.id, actor.email, actor.displayName, actor.role, token, config.jwt().ttlSeconds());
    }
}
