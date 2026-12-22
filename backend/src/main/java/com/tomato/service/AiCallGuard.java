package com.tomato.service;

import com.tomato.config.TomatoConfig;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.Optional;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Lightweight, zero-dependency guard protecting the external Gemini API:
 * - Fast-skips when disabled or API key is blank
 * - Caps concurrent in-flight AI calls via Semaphore
 * - Opens a cooldown circuit after consecutive failures (immediately on 429/quota errors),
 *   then allows a single half-open probe before closing again.
 */
@ApplicationScoped
public class AiCallGuard {

    public enum Decision {
        ALLOWED,
        DISABLED,
        BUSY,
        CIRCUIT_OPEN
    }

    public static final class Permit implements AutoCloseable {
        private final Decision decision;
        private final boolean probe;
        private final Runnable onRelease;
        private final AtomicBoolean released = new AtomicBoolean(false);

        private Permit(Decision decision, boolean probe, Runnable onRelease) {
            this.decision = decision;
            this.probe = probe;
            this.onRelease = onRelease;
        }

        public Decision decision() {
            return decision;
        }

        public boolean allowed() {
            return decision == Decision.ALLOWED;
        }

        public boolean isProbe() {
            return probe;
        }

        @Override
        public void close() {
            if (onRelease != null && released.compareAndSet(false, true)) {
                onRelease.run();
            }
        }
    }

    private static final Permit DISABLED_PERMIT = new Permit(Decision.DISABLED, false, null);
    private static final Permit BUSY_PERMIT = new Permit(Decision.BUSY, false, null);
    private static final Permit OPEN_PERMIT = new Permit(Decision.CIRCUIT_OPEN, false, null);

    @Inject
    TomatoConfig config;

    @ConfigProperty(name = "quarkus.langchain4j.ai.gemini.api-key")
    Optional<String> geminiApiKey;

    private boolean enabled;
    private int failureThreshold;
    private long cooldownMs;
    private Semaphore concurrency;
    private LongSupplier clockMs = System::currentTimeMillis;

    private final AtomicInteger consecutiveFailures = new AtomicInteger(0);
    private final AtomicLong openUntilMs = new AtomicLong(0L);
    private final AtomicBoolean halfOpenInFlight = new AtomicBoolean(false);

    @PostConstruct
    void init() {
        TomatoConfig.AiConfig ai = config.ai();
        boolean hasKey = geminiApiKey != null && geminiApiKey.isPresent() && !geminiApiKey.get().isBlank();
        configure(ai.enabled() && hasKey, ai.maxConcurrent(), ai.failureThreshold(), ai.cooldownSeconds(), System::currentTimeMillis);
    }

    void configure(boolean enabled, int maxConcurrent, int failureThreshold, long cooldownSeconds, LongSupplier clockMs) {
        this.enabled = enabled;
        this.failureThreshold = Math.max(1, failureThreshold);
        this.cooldownMs = Math.max(1_000L, cooldownSeconds * 1_000L);
        this.concurrency = new Semaphore(Math.max(1, maxConcurrent));
        this.clockMs = clockMs;
        this.consecutiveFailures.set(0);
        this.openUntilMs.set(0L);
        this.halfOpenInFlight.set(false);
    }

    public Permit tryAcquire() {
        if (!enabled) {
            return DISABLED_PERMIT;
        }
        long now = clockMs.getAsLong();
        long until = openUntilMs.get();
        boolean probe = false;
        if (until > 0L) {
            if (now < until || !halfOpenInFlight.compareAndSet(false, true)) {
                return OPEN_PERMIT;
            }
            probe = true;
        }
        if (!concurrency.tryAcquire()) {
            if (probe) {
                halfOpenInFlight.set(false);
            }
            return BUSY_PERMIT;
        }
        final boolean isProbe = probe;
        return new Permit(Decision.ALLOWED, isProbe, () -> {
            concurrency.release();
            if (isProbe) {
                halfOpenInFlight.set(false);
            }
        });
    }

    public void recordSuccess() {
        consecutiveFailures.set(0);
        openUntilMs.set(0L);
        halfOpenInFlight.set(false);
    }

    public void recordFailure(Throwable error) {
        long now = clockMs.getAsLong();
        int count = consecutiveFailures.incrementAndGet();
        if (isRateLimitOrQuota(error) || count >= failureThreshold || halfOpenInFlight.get()) {
            openUntilMs.set(now + cooldownMs);
        }
    }

    static boolean isRateLimitOrQuota(Throwable error) {
        Throwable curr = error;
        while (curr != null) {
            String msg = curr.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase();
                if (lower.contains("429") || lower.contains("resource_exhausted")
                        || lower.contains("rate limit") || lower.contains("quota")) {
                    return true;
                }
            }
            curr = curr.getCause();
        }
        return false;
    }
}
