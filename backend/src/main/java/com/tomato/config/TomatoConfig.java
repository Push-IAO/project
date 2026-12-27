package com.tomato.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

import java.util.List;

@ConfigMapping(prefix = "tomato")
public interface TomatoConfig {

    JwtConfig jwt();

    PaymentsConfig payments();

    EvalConfig eval();

    DispatchConfig dispatch();

    BatchingConfig batching();

    SurgeConfig surge();

    RateLimitConfig rateLimit();

    AiConfig ai();

    interface JwtConfig {
        String secret();
        String issuer();
        @WithDefault("86400")
        long ttlSeconds();
    }

    interface PaymentsConfig {
        @WithDefault("whsec_aiopen_r2_test")
        String webhookSecret();
        @WithDefault("300")
        long maxSkewSeconds();
    }

    interface EvalConfig {
        @WithDefault("false")
        boolean enabled();
    }

    interface DispatchConfig {
        @WithDefault("30")
        int offerTtlSeconds();
        @WithDefault("60")
        int riderOfflineSeconds();
        @WithDefault("3,6,10,20")
        List<Double> radiiKm();
        @WithDefault("25.0")
        double avgSpeedKmh();
        @WithDefault("1.35")
        double roadFactor();
        @WithDefault("10")
        int maxAttempts();
        @WithDefault("900")
        long prepDelayThresholdSeconds();
        @WithDefault("120")
        long dispatchDelayThresholdSeconds();
        @WithDefault("600")
        long pickupDelayThresholdSeconds();
        @WithDefault("60")
        long riderStallThresholdSeconds();
        @WithDefault("1.5")
        double transitDelayMultiplier();
        @WithDefault("true")
        boolean workerEnabled();
        @WithDefault("4")
        int workerConcurrency();
        @WithDefault("2000")
        long streamMaxLen();
        @WithDefault("500")
        long dlqMaxLen();
        @WithDefault("200")
        int maxCandidatesPerRadius();
        @WithDefault("300")
        int triedTtlSeconds();
        @WithDefault("20")
        int reconcileStuckAfterSeconds();
        @WithDefault("50")
        int reconcileBatchSize();
        @WithDefault("60")
        int reconcileCooldownSeconds();
        @WithDefault("1800")
        int reconcileMaxAgeSeconds();
        @WithDefault("true")
        boolean hygieneEnabled();
        @WithDefault("70")
        int hygieneSoftThresholdPercent();
        @WithDefault("85")
        int hygieneHardThresholdPercent();
        @WithDefault("1000")
        int hygieneMaxScanKeys();
        @WithDefault("3600")
        int riderMetaTtlSeconds();
        @WithDefault("3600")
        int idempotencyTtlSeconds();
        @WithDefault("3600")
        int assignedTtlSeconds();
    }

    interface BatchingConfig {
        @WithDefault("true")
        boolean enabled();
        @WithDefault("1.5")
        double maxPickupDetourKm();
        @WithDefault("3.0")
        double maxDropoffDetourKm();
        @WithDefault("0.35")
        double minBearingCosine();
        @WithDefault("8.0")
        double maxDetourMinutes();
    }

    interface SurgeConfig {
        @WithDefault("true")
        boolean enabled();
        @WithDefault("0.025")
        double cellSizeDegrees();
        @WithDefault("300")
        int demandWindowSeconds();
        @WithDefault("2.0")
        double maxMultiplier();
        @WithDefault("0.6")
        double batchBoostFactor();
        @WithDefault("3.0")
        double zoneRadiusKm();
    }

    interface RateLimitConfig {
        @WithDefault("true")
        boolean enabled();
        @WithDefault("60")
        int windowSeconds();
        @WithDefault("20")
        int authLimit();
        @WithDefault("30")
        int ordersLimit();
        @WithDefault("60")
        int locationLimit();
        @WithDefault("10")
        int supportLimit();
        @WithDefault("300")
        int defaultLimit();
    }

    interface AiConfig {
        @WithDefault("true")
        boolean enabled();
        @WithDefault("4")
        int maxConcurrent();
        @WithDefault("3")
        int failureThreshold();
        @WithDefault("60")
        long cooldownSeconds();
    }
}
