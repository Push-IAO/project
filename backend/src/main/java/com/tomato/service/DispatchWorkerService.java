package com.tomato.service;

import com.tomato.config.RedisKeys;
import com.tomato.config.TomatoConfig;
import com.tomato.repositories.DispatchOfferRepository;
import com.tomato.repositories.DispatchOfferRepository.ExpiredOfferRef;
import com.tomato.repositories.OrderRepository;
import com.tomato.repositories.OrderRepository.StuckOrderRef;
import com.tomato.utils.ParseUtils;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.redis.datasource.sortedset.ScoreRange;
import io.quarkus.redis.datasource.stream.StreamMessage;
import io.quarkus.redis.datasource.stream.XReadGroupArgs;
import io.quarkus.redis.datasource.value.SetArgs;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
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
    // Tracks whether an idle DB stale-offer sweep already returned 0 rows so Neon can sleep when idle.
    private final AtomicBoolean idleDbSweepClean = new AtomicBoolean(false);
    // Advances across pages of stuck READY orders to prevent head-of-line starvation behind LIMIT.
    private volatile Instant reconcileCursor;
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

    @Inject
    OrderRepository orderRepository;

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
                handlePollError(e);
            }
        }
    }

    void handlePollError(RuntimeException e) {
        if (isNoGroupError(e)) {
            LOG.warnf("Dispatch stream/group missing (NOGROUP); recreating consumer group: %s", e.getMessage());
            queueService.ensureConsumerGroup();
            sleepQuietly(200);
            return;
        }
        LOG.warnf("Dispatch worker poll error: %s", e.getMessage());
        sleepQuietly(500);
    }

    private static boolean isNoGroupError(Throwable e) {
        Throwable curr = e;
        while (curr != null) {
            String msg = curr.getMessage();
            if (msg != null && msg.contains("NOGROUP")) {
                return true;
            }
            curr = curr.getCause();
        }
        return false;
    }

    void processMessage(StreamMessage<String, String, String> msg) {
        if (!running.get()) {
            return;
        }
        Map<String, String> payload = msg.payload();
        String rawOrderId = payload.get("order_id");
        int attempt = ParseUtils.parseInt(payload.get("attempt"), 1);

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
    public void sweepExpiredOffersAndRetries() {
        if (!config.dispatch().workerEnabled() || !running.get()) {
            return;
        }
        long nowMs = System.currentTimeMillis();
        promoteDueRetries(nowMs);
        expireDueOffers(nowMs);
    }

    /**
     * Self-healing DB reconciler:
     * 1) Expires any PENDING offers past expires_at even if Redis lost their deadline.
     * 2) Rescues READY orders stranded in DLQ or unacked stream PELs, clearing dispatch:tried so
     *    previously busy/expired riders become eligible again.
     */
    @Scheduled(every = "15s")
    public void reconcileStuckOrdersAndOffers() {
        if (!config.dispatch().workerEnabled() || !running.get()) {
            return;
        }
        reconcileOnce(Instant.now());
    }

    void reconcileOnce(Instant now) {
        int batchSize = Math.max(1, config.dispatch().reconcileBatchSize());
        int stuckAfterSec = Math.max(5, config.dispatch().reconcileStuckAfterSeconds());
        int cooldownSec = Math.max(1, config.dispatch().reconcileCooldownSeconds());
        int maxAgeSec = Math.max(stuckAfterSec + 1, config.dispatch().reconcileMaxAgeSeconds());
        long onlineSinceMs = now.toEpochMilli() - Math.max(1, config.dispatch().riderOfflineSeconds()) * 1000L;

        long onlineRiders;
        boolean hasOfferDeadlines;
        try {
            onlineRiders = countOnlineRiders(onlineSinceMs);
            hasOfferDeadlines = onlineRiders > 0 || hasAnyOfferDeadlines();
        } catch (RuntimeException e) {
            if (running.get() && !isShutdownError(e)) {
                LOG.warnf("Reconciler Redis pre-check failed: %s", e.getMessage());
            }
            return;
        }

        // Skip DB completely when no riders are online, no offers are pending, and boot sweep was clean.
        if (onlineRiders == 0 && !hasOfferDeadlines && idleDbSweepClean.get()) {
            return;
        }

        List<ExpiredOfferRef> staleExpired;
        boolean staleSweepSucceeded = false;
        try {
            staleExpired = persistStaleExpiredOffers(now, batchSize * 2);
            staleSweepSucceeded = true;
        } catch (RuntimeException e) {
            if (running.get() && !isShutdownError(e)) {
                LOG.warnf("Stale offer reconciliation failed: %s", e.getMessage());
            }
            staleExpired = List.of();
        }
        for (ExpiredOfferRef ref : staleExpired) {
            cleanupOfferRedisKeys(ref.offerId(), ref.orderId(), ref.riderId());
        }

        // Do not re-queue READY orders when zero riders are online to receive offers.
        if (onlineRiders == 0) {
            if (!hasOfferDeadlines && staleSweepSucceeded && staleExpired.isEmpty()) {
                idleDbSweepClean.set(true);
            }
            if (!staleExpired.isEmpty()) {
                LOG.infof("Reconciled dispatch state: expired=%d stale offer(s), re-queued=0 stuck READY order(s)",
                        staleExpired.size());
            }
            return;
        }

        idleDbSweepClean.set(false);
        Instant minReadyAt = now.minusSeconds(maxAgeSec);
        Instant readyBefore = now.minusSeconds(stuckAfterSec);
        Instant cursor = reconcileCursor;
        Instant queryAfter = (cursor != null && cursor.isAfter(minReadyAt) && cursor.isBefore(readyBefore))
                ? cursor
                : minReadyAt;

        List<StuckOrderRef> stuckOrders;
        try {
            stuckOrders = loadStuckReadyOrders(queryAfter, readyBefore, now, batchSize);
        } catch (RuntimeException e) {
            if (running.get() && !isShutdownError(e)) {
                LOG.warnf("Stuck order reconciliation failed: %s", e.getMessage());
            }
            return;
        }

        if (stuckOrders.size() == batchSize) {
            Instant lastReadyAt = stuckOrders.get(stuckOrders.size() - 1).readyAt();
            reconcileCursor = lastReadyAt;
        } else {
            reconcileCursor = null;
        }

        int requeued = 0;
        for (StuckOrderRef ref : stuckOrders) {
            UUID orderId = ref.id();
            if (redis.key(String.class).exists(RedisKeys.dispatchAssigned(orderId))) {
                continue;
            }
            String cooldownKey = RedisKeys.dispatchReconcileCooldown(orderId);
            boolean acquired = redis.value(String.class)
                    .setGet(cooldownKey, "1", new SetArgs().nx().ex(cooldownSec)) == null;
            if (!acquired) {
                continue;
            }
            redis.key(String.class).del(RedisKeys.dispatchTried(orderId));
            queueService.enqueueOrder(orderId, 1);
            requeued++;
        }
        if (!staleExpired.isEmpty() || requeued > 0) {
            LOG.infof("Reconciled dispatch state: expired=%d stale offer(s), re-queued=%d stuck READY order(s)",
                    staleExpired.size(), requeued);
        }
    }

    long countOnlineRiders(long onlineSinceMs) {
        return redis.sortedSet(String.class)
                .zcount(RedisKeys.RIDERS_HEARTBEAT, ScoreRange.from((double) onlineSinceMs, Double.POSITIVE_INFINITY));
    }

    boolean hasAnyOfferDeadlines() {
        return redis.sortedSet(String.class).zcard(RedisKeys.DISPATCH_OFFER_DEADLINES) > 0;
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

    void expireDueOffers(long nowMs) {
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

        record DueEntry(String member, UUID offerId, UUID orderId, UUID riderId) {
        }
        List<DueEntry> validEntries = new ArrayList<>(due.size());
        List<UUID> expiredOfferIds = new ArrayList<>(due.size());

        for (String member : due) {
            String[] parts = member.split(":");
            if (parts.length != 3) {
                redis.sortedSet(String.class).zrem(RedisKeys.DISPATCH_OFFER_DEADLINES, member);
                continue;
            }
            try {
                UUID offerId = UUID.fromString(parts[0]);
                UUID orderId = UUID.fromString(parts[1]);
                UUID riderId = UUID.fromString(parts[2]);
                validEntries.add(new DueEntry(member, offerId, orderId, riderId));
                expiredOfferIds.add(offerId);
            } catch (IllegalArgumentException ignored) {
                redis.sortedSet(String.class).zrem(RedisKeys.DISPATCH_OFFER_DEADLINES, member);
            }
        }

        if (expiredOfferIds.isEmpty()) {
            return;
        }

        // Persist DB expiration FIRST so a transient DB error leaves Redis deadlines intact for retry.
        int updated;
        try {
            updated = persistExpiredOffers(expiredOfferIds, Instant.ofEpochMilli(nowMs));
        } catch (RuntimeException e) {
            if (running.get() && !isShutdownError(e)) {
                LOG.warnf("Offer expiry DB update failed; keeping %d deadline(s) in Redis for retry: %s",
                        expiredOfferIds.size(), e.getMessage());
            }
            return;
        }

        List<String> offerKeysToDelete = new ArrayList<>(validEntries.size());
        Set<UUID> claimedOrdersToRetry = new HashSet<>();
        for (DueEntry entry : validEntries) {
            if (redis.sortedSet(String.class).zrem(RedisKeys.DISPATCH_OFFER_DEADLINES, entry.member()) == 0) {
                continue;
            }
            offerKeysToDelete.add(RedisKeys.dispatchOffer(entry.offerId()));
            redis.set(String.class).srem(RedisKeys.riderPendingOffers(entry.riderId()), entry.offerId().toString());
            claimedOrdersToRetry.add(entry.orderId());
        }
        if (!offerKeysToDelete.isEmpty()) {
            redis.key(String.class).del(offerKeysToDelete.toArray(new String[0]));
        }

        if (updated > 0) {
            LOG.infof("Expired %d dispatch offer(s); re-enqueueing %d order(s)", updated, claimedOrdersToRetry.size());
        }
        for (UUID orderId : claimedOrdersToRetry) {
            if (!redis.key(String.class).exists(RedisKeys.dispatchAssigned(orderId))) {
                queueService.enqueueOrder(orderId, 1);
            }
        }
    }

    int persistExpiredOffers(List<UUID> offerIds, Instant now) {
        return QuarkusTransaction.requiringNew().call(() -> offerRepository.batchExpireOffers(offerIds, now));
    }

    List<ExpiredOfferRef> persistStaleExpiredOffers(Instant now, int limit) {
        return QuarkusTransaction.requiringNew().call(() -> offerRepository.expireStalePendingOffersReturningRefs(now, limit));
    }

    List<StuckOrderRef> loadStuckReadyOrders(Instant readyAfter, Instant readyBefore, Instant now, int limit) {
        return QuarkusTransaction.requiringNew().call(() -> orderRepository.findStuckReadyOrders(readyAfter, readyBefore, now, limit));
    }

    private void cleanupOfferRedisKeys(UUID offerId, UUID orderId, UUID riderId) {
        String member = RedisKeys.offerDeadlineMember(offerId, orderId, riderId);
        redis.sortedSet(String.class).zrem(RedisKeys.DISPATCH_OFFER_DEADLINES, member);
        redis.key(String.class).del(RedisKeys.dispatchOffer(offerId));
        redis.set(String.class).srem(RedisKeys.riderPendingOffers(riderId), offerId.toString());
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
