package com.tomato.service;

import com.tomato.config.RedisKeys;
import com.tomato.config.TomatoConfig;
import com.tomato.repositories.DispatchOfferRepository;
import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.redis.datasource.sortedset.ScoreRange;
import io.quarkus.redis.datasource.stream.StreamMessage;
import io.quarkus.redis.datasource.stream.XReadGroupArgs;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Background consumer reading Redis Stream `dispatch:orders` using a bounded pool of virtual threads,
 * with graceful shutdown so EntityManagerFactory never closes out from under an in-flight attempt.
 */
@ApplicationScoped
public class DispatchWorkerService {

    private static final Logger LOG = Logger.getLogger(DispatchWorkerService.class);

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final String consumerPrefix = "worker-" + UUID.randomUUID().toString().substring(0, 8);
    private ExecutorService pollerExecutor;
    private ExecutorService taskExecutor;
    private Semaphore concurrencyLimit;

    @Inject
    TomatoConfig config;

    @Inject
    RedisDataSource redis;

    @Inject
    DispatchQueueService queueService;

    @Inject
    DispatchAttemptService attemptService;

    @Inject
    DispatchOfferRepository offerRepository;

    void onStart(@Observes StartupEvent event) {
        if (!config.dispatch().workerEnabled()) {
            return;
        }
        int concurrency = Math.max(1, config.dispatch().workerConcurrency());
        running.set(true);
        concurrencyLimit = new Semaphore(concurrency);
        taskExecutor = Executors.newVirtualThreadPerTaskExecutor();
        pollerExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "tomato-dispatch-poller");
            t.setDaemon(true);
            return t;
        });
        pollerExecutor.submit(this::consumeLoop);
    }

    void onStop(@Observes ShutdownEvent event) {
        running.set(false);
        if (pollerExecutor != null) {
            pollerExecutor.shutdownNow();
            awaitQuietly(pollerExecutor, 2);
        }
        if (taskExecutor != null) {
            taskExecutor.shutdown();
            awaitQuietly(taskExecutor, 3);
            taskExecutor.shutdownNow();
        }
    }

    private void consumeLoop() {
        queueService.ensureConsumerGroup();
        while (running.get() && !Thread.currentThread().isInterrupted()) {
            try {
                List<StreamMessage<String, String, String>> messages = redis.stream(String.class).xreadgroup(
                        RedisKeys.DISPATCH_GROUP,
                        consumerPrefix,
                        Map.of(RedisKeys.DISPATCH_STREAM, ">"),
                        new XReadGroupArgs().count(10).block(Duration.ofSeconds(1))
                );
                if (messages == null || messages.isEmpty()) {
                    continue;
                }
                for (StreamMessage<String, String, String> msg : messages) {
                    if (!running.get()) {
                        break;
                    }
                    concurrencyLimit.acquire();
                    taskExecutor.submit(() -> {
                        try {
                            processMessage(msg);
                        } finally {
                            concurrencyLimit.release();
                        }
                    });
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (RuntimeException e) {
                if (!running.get()) {
                    break;
                }
                LOG.warnf("Dispatch worker poll error: %s", e.getMessage());
                sleepQuietly(500);
            }
        }
    }

    void processMessage(StreamMessage<String, String, String> msg) {
        if (!running.get()) {
            return;
        }
        Map<String, String> payload = msg.payload();
        String rawOrderId = payload.get("order_id");
        int attempt = parseInt(payload.get("attempt"), 1);

        if (rawOrderId == null) {
            ack(msg.id());
            return;
        }
        UUID orderId;
        try {
            orderId = UUID.fromString(rawOrderId);
        } catch (IllegalArgumentException e) {
            ack(msg.id());
            return;
        }

        try {
            attemptService.dispatchOrder(orderId, attempt);
        } catch (RuntimeException e) {
            if (!running.get() || isShutdownError(e)) {
                return;
            }
            LOG.errorf(e, "Failed dispatching order %s (attempt %d)", orderId, attempt);
            if (attempt < config.dispatch().maxAttempts()) {
                queueService.scheduleRetry(orderId, attempt + 1, System.currentTimeMillis() + 1_000L);
            } else {
                queueService.sendToDlq(orderId, attempt, "exception:" + e.getMessage());
            }
        } finally {
            if (running.get()) {
                ack(msg.id());
            }
        }
    }

    @Scheduled(every = "1s")
    @Transactional
    public void sweepExpiredOffersAndRetries() {
        if (!config.dispatch().workerEnabled() || !running.get()) {
            return;
        }
        long nowMs = System.currentTimeMillis();
        promoteDueRetries(nowMs);
        expireDueOffers(nowMs);
    }

    private void promoteDueRetries(long nowMs) {
        List<String> dueRetries;
        try {
            dueRetries = redis.sortedSet(String.class)
                    .zrangebyscore(RedisKeys.DISPATCH_RETRY_ZSET, ScoreRange.from(Double.NEGATIVE_INFINITY, (double) nowMs));
        } catch (RuntimeException e) {
            if (running.get()) {
                LOG.warnf("Retry queue sweep error: %s", e.getMessage());
            }
            return;
        }
        if (dueRetries == null || dueRetries.isEmpty()) {
            return;
        }
        for (String member : dueRetries) {
            if (redis.sortedSet(String.class).zrem(RedisKeys.DISPATCH_RETRY_ZSET, member) == 0) {
                continue;
            }
            String[] parts = member.split(":");
            if (parts.length != 2) {
                continue;
            }
            try {
                UUID orderId = UUID.fromString(parts[0]);
                int attempt = Integer.parseInt(parts[1]);
                if (!redis.key(String.class).exists(RedisKeys.dispatchAssigned(orderId))) {
                    queueService.enqueueOrder(orderId, attempt);
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    private void expireDueOffers(long nowMs) {
        List<String> due;
        try {
            due = redis.sortedSet(String.class)
                    .zrangebyscore(RedisKeys.DISPATCH_OFFER_DEADLINES, ScoreRange.from(Double.NEGATIVE_INFINITY, (double) nowMs));
        } catch (RuntimeException e) {
            if (running.get()) {
                LOG.warnf("Offer expiry sweep error: %s", e.getMessage());
            }
            return;
        }
        if (due == null || due.isEmpty()) {
            return;
        }

        List<UUID> expiredOfferIds = new ArrayList<>(due.size());
        List<String> offerKeysToDelete = new ArrayList<>(due.size());
        Set<UUID> ordersToRetry = new HashSet<>();

        for (String member : due) {
            if (redis.sortedSet(String.class).zrem(RedisKeys.DISPATCH_OFFER_DEADLINES, member) == 0) {
                continue;
            }
            String[] parts = member.split(":");
            if (parts.length != 3) {
                continue;
            }
            try {
                UUID offerId = UUID.fromString(parts[0]);
                UUID orderId = UUID.fromString(parts[1]);
                UUID riderId = UUID.fromString(parts[2]);
                expiredOfferIds.add(offerId);
                offerKeysToDelete.add(RedisKeys.dispatchOffer(offerId));
                ordersToRetry.add(orderId);
                redis.set(String.class).srem(RedisKeys.riderPendingOffers(riderId), offerId.toString());
            } catch (IllegalArgumentException ignored) {
            }
        }

        if (expiredOfferIds.isEmpty()) {
            return;
        }

        redis.key(String.class).del(offerKeysToDelete.toArray(new String[0]));

        int updated = offerRepository.batchExpireOffers(expiredOfferIds, Instant.ofEpochMilli(nowMs));
        if (updated > 0) {
            LOG.infof("Expired %d dispatch offer(s); re-enqueueing %d order(s)", updated, ordersToRetry.size());
        }
        for (UUID orderId : ordersToRetry) {
            if (!redis.key(String.class).exists(RedisKeys.dispatchAssigned(orderId))) {
                queueService.enqueueOrder(orderId, 1);
            }
        }
    }

    private void ack(String messageId) {
        try {
            redis.stream(String.class).xack(RedisKeys.DISPATCH_STREAM, RedisKeys.DISPATCH_GROUP, messageId);
        } catch (RuntimeException e) {
            if (running.get() && !isShutdownError(e)) {
                LOG.warnf("Failed to XACK dispatch message %s: %s", messageId, e.getMessage());
            }
        }
    }

    private static boolean isShutdownError(Throwable e) {
        Throwable curr = e;
        while (curr != null) {
            if (curr instanceof InterruptedException) {
                return true;
            }
            String msg = curr.getMessage();
            if (msg != null && msg.contains("EntityManagerFactory is closed")) {
                return true;
            }
            curr = curr.getCause();
        }
        return false;
    }

    private static void awaitQuietly(ExecutorService exec, long seconds) {
        try {
            exec.awaitTermination(seconds, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static int parseInt(String raw, int fallback) {
        if (raw == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static void sleepQuietly(long ms) {
        if (ms <= 0) {
            return;
        }
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
