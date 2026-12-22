package com.tomato.service;

import com.tomato.config.RedisKeys;
import com.tomato.config.TomatoConfig;
import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.redis.datasource.stream.XAddArgs;
import io.vertx.redis.client.Command;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.Map;
import java.util.UUID;

/**
 * Producer side of the Redis Streams async dispatch queue and ZSET retry delay queue.
 * Orders are always enqueued here after commit—never dispatched inside HTTP request handlers.
 */
@ApplicationScoped
public class DispatchQueueService {

    private static final Logger LOG = Logger.getLogger(DispatchQueueService.class);

    @Inject
    TomatoConfig config;

    @Inject
    RedisDataSource redis;

    public void ensureConsumerGroup() {
        try {
            redis.execute(Command.XGROUP, "CREATE", RedisKeys.DISPATCH_STREAM, RedisKeys.DISPATCH_GROUP, "0", "MKSTREAM");
        } catch (RuntimeException e) {
            String msg = e.getMessage();
            if (msg == null || !msg.contains("BUSYGROUP")) {
                LOG.warnf("Could not ensure dispatch consumer group: %s", msg);
            }
        }
    }

    public void enqueueOrder(UUID orderId, int attempt) {
        redis.stream(String.class).xadd(
                RedisKeys.DISPATCH_STREAM,
                new XAddArgs().maxlen(config.dispatch().streamMaxLen()).nearlyExactTrimming(),
                Map.of(
                        "order_id", orderId.toString(),
                        "attempt", Integer.toString(attempt),
                        "enqueued_at", Long.toString(System.currentTimeMillis())
                )
        );
    }

    // Schedules delayed retries in a ZSET so the single stream consumer thread never blocks on sleep().
    public void scheduleRetry(UUID orderId, int nextAttempt, long runAtMs) {
        String member = orderId + ":" + nextAttempt;
        redis.sortedSet(String.class).zadd(RedisKeys.DISPATCH_RETRY_ZSET, (double) runAtMs, member);
    }

    public void sendToDlq(UUID orderId, int attempt, String reason) {
        redis.stream(String.class).xadd(
                RedisKeys.DISPATCH_DLQ,
                new XAddArgs().maxlen(config.dispatch().dlqMaxLen()).nearlyExactTrimming(),
                Map.of(
                        "order_id", orderId.toString(),
                        "attempt", Integer.toString(attempt),
                        "reason", reason,
                        "failed_at", Long.toString(System.currentTimeMillis())
                )
        );
    }
}
