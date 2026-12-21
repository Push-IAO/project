package com.tomato.service;

import com.tomato.config.RedisKeys;
import com.tomato.dtos.OrderDtos.OrderTrackingEvent;
import com.tomato.utils.JsonCodec;
import io.quarkus.redis.datasource.ReactiveRedisDataSource;
import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.redis.datasource.pubsub.ReactivePubSubCommands;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.scheduler.Scheduled;
import io.smallrye.mutiny.subscription.Cancellable;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.ws.rs.sse.OutboundSseEvent;
import jakarta.ws.rs.sse.Sse;
import jakarta.ws.rs.sse.SseEventSink;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * Fans out live order tracking events from Redis Pub/Sub to connected SSE clients.
 * O(1) lookup by orderId, lock-free iteration over subscribers via CopyOnWriteArraySet.
 */
@ApplicationScoped
public class TrackingHubService {

    private static final Logger LOG = Logger.getLogger(TrackingHubService.class);

    public record Subscriber(SseEventSink sink, Sse sse) {
    }

    private final ConcurrentHashMap<UUID, CopyOnWriteArraySet<Subscriber>> subscribers = new ConcurrentHashMap<>();
    private volatile Cancellable patternSubscription;

    @Inject
    RedisDataSource redis;

    @Inject
    ReactiveRedisDataSource reactiveRedis;

    @Inject
    JsonCodec json;

    void onStart(@Observes StartupEvent event) {
        try {
            ReactivePubSubCommands<String> pubsub = reactiveRedis.pubsub(String.class);
            patternSubscription = pubsub.subscribeAsMessagesToPatterns(RedisKeys.TRACK_CHANNEL_PATTERN)
                    .subscribe()
                    .with(
                            msg -> onRedisMessage(msg.getChannel(), msg.getPayload()),
                            err -> LOG.warnf("Redis Pub/Sub tracking stream error: %s", err.getMessage())
                    );
        } catch (RuntimeException e) {
            LOG.warnf("Redis Pub/Sub tracking subscription not started: %s", e.getMessage());
        }
    }

    void onStop(@Observes ShutdownEvent event) {
        if (patternSubscription != null) {
            patternSubscription.cancel();
        }
        subscribers.values().forEach(set -> set.forEach(sub -> {
            try {
                if (!sub.sink().isClosed()) {
                    sub.sink().close();
                }
            } catch (IOException | RuntimeException ignored) {
            }
        }));
        subscribers.clear();
    }

    public void register(UUID orderId, SseEventSink sink, Sse sse, OrderTrackingEvent initialSnapshot) {
        Subscriber sub = new Subscriber(sink, sse);
        subscribers.computeIfAbsent(orderId, k -> new CopyOnWriteArraySet<>()).add(sub);
        sendEvent(orderId, sub, initialSnapshot);
        if (initialSnapshot.status() != null && initialSnapshot.status().isTerminal()) {
            closeAndRemove(orderId, sub);
        }
    }

    public void publish(OrderTrackingEvent event) {
        if (event == null || event.order_id() == null) {
            return;
        }
        String payload = json.toJson(event);
        try {
            redis.pubsub(String.class).publish(RedisKeys.trackChannel(event.order_id()), payload);
        } catch (RuntimeException e) {
            LOG.warnf("Redis publish failed for order %s, delivering locally: %s", event.order_id(), e.getMessage());
            deliverLocally(event.order_id(), event, payload);
        }
    }

    @Scheduled(every = "15s")
    void sendKeepalives() {
        if (subscribers.isEmpty()) {
            return;
        }
        subscribers.forEach((orderId, set) -> {
            for (Subscriber sub : set) {
                if (sub.sink().isClosed()) {
                    remove(orderId, sub);
                    continue;
                }
                OutboundSseEvent comment = sub.sse().newEventBuilder()
                        .comment("keepalive")
                        .build();
                sub.sink().send(comment).whenComplete((ignored, err) -> {
                    if (err != null) {
                        closeAndRemove(orderId, sub);
                    }
                });
            }
        });
    }

    private void onRedisMessage(String channel, String payload) {
        if (channel == null || !channel.startsWith(RedisKeys.TRACK_CHANNEL_PREFIX)) {
            return;
        }
        String idPart = channel.substring(RedisKeys.TRACK_CHANNEL_PREFIX.length());
        UUID orderId;
        try {
            orderId = UUID.fromString(idPart);
        } catch (IllegalArgumentException e) {
            return;
        }
        if (!subscribers.containsKey(orderId)) {
            return;
        }
        try {
            OrderTrackingEvent event = json.fromJson(payload, OrderTrackingEvent.class);
            deliverLocally(orderId, event, payload);
        } catch (RuntimeException e) {
            LOG.warnf("Malformed tracking event on %s: %s", channel, e.getMessage());
        }
    }

    private void deliverLocally(UUID orderId, OrderTrackingEvent event, String payload) {
        CopyOnWriteArraySet<Subscriber> set = subscribers.get(orderId);
        if (set == null || set.isEmpty()) {
            return;
        }
        boolean terminal = event.status() != null && event.status().isTerminal();
        for (Subscriber sub : set) {
            if (sub.sink().isClosed()) {
                remove(orderId, sub);
                continue;
            }
            OutboundSseEvent sseEvent = sub.sse().newEventBuilder()
                    .name(event.event() != null ? event.event() : "update")
                    .data(String.class, payload)
                    .build();
            sub.sink().send(sseEvent).whenComplete((ignored, err) -> {
                if (err != null || terminal) {
                    closeAndRemove(orderId, sub);
                }
            });
        }
    }

    private void sendEvent(UUID orderId, Subscriber sub, OrderTrackingEvent event) {
        String payload = json.toJson(event);
        OutboundSseEvent sseEvent = sub.sse().newEventBuilder()
                .name(event.event() != null ? event.event() : "snapshot")
                .data(String.class, payload)
                .build();
        sub.sink().send(sseEvent).whenComplete((ignored, err) -> {
            if (err != null) {
                closeAndRemove(orderId, sub);
            }
        });
    }

    private void remove(UUID orderId, Subscriber sub) {
        CopyOnWriteArraySet<Subscriber> set = subscribers.get(orderId);
        if (set != null) {
            set.remove(sub);
            if (set.isEmpty()) {
                subscribers.remove(orderId, set);
            }
        }
    }

    private void closeAndRemove(UUID orderId, Subscriber sub) {
        remove(orderId, sub);
        try {
            if (!sub.sink().isClosed()) {
                sub.sink().close();
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }
}
