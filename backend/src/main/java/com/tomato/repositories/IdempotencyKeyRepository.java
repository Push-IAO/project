package com.tomato.repositories;

import com.tomato.entities.IdempotencyKeyEntity;
import io.quarkus.hibernate.orm.panache.PanacheRepositoryBase;
import jakarta.enterprise.context.ApplicationScoped;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@ApplicationScoped
public class IdempotencyKeyRepository implements PanacheRepositoryBase<IdempotencyKeyEntity, UUID> {

    public Optional<IdempotencyKeyEntity> findByActorAndKey(UUID actorId, String key) {
        return find("actorId = ?1 AND idempotencyKey = ?2", actorId, key).firstResultOptional();
    }

    public boolean insertIfAbsent(UUID id, UUID actorId, String key, String requestHash, UUID orderId, Instant now) {
        int inserted = getEntityManager().createNativeQuery("""
                        INSERT INTO idempotency_keys (id, actor_id, idempotency_key, request_hash, order_id, created_at)
                        VALUES (:id, :actorId, :key, :hash, :orderId, :now)
                        ON CONFLICT (actor_id, idempotency_key) DO NOTHING
                        """)
                .setParameter("id", id)
                .setParameter("actorId", actorId)
                .setParameter("key", key)
                .setParameter("hash", requestHash)
                .setParameter("orderId", orderId)
                .setParameter("now", Timestamp.from(now))
                .executeUpdate();
        return inserted == 1;
    }
}
