package com.tomato.repositories;

import com.tomato.entities.DelayClassificationEntity;
import com.tomato.entities.DelayReason;
import io.quarkus.hibernate.orm.panache.PanacheRepositoryBase;
import jakarta.enterprise.context.ApplicationScoped;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@ApplicationScoped
public class DelayClassificationRepository implements PanacheRepositoryBase<DelayClassificationEntity, UUID> {

    public void upsert(UUID id, UUID orderId, DelayReason reason, String explanation, double minutesDelayed, Instant now) {
        getEntityManager().createNativeQuery("""
                        INSERT INTO delay_classifications (id, order_id, reason_code, explanation, minutes_delayed, classified_at)
                        VALUES (:id, :orderId, :reason, :explanation, :minutes, :now)
                        ON CONFLICT (order_id) DO UPDATE SET
                            reason_code = EXCLUDED.reason_code,
                            explanation = EXCLUDED.explanation,
                            minutes_delayed = EXCLUDED.minutes_delayed,
                            classified_at = EXCLUDED.classified_at
                        """)
                .setParameter("id", id)
                .setParameter("orderId", orderId)
                .setParameter("reason", reason.name())
                .setParameter("explanation", explanation)
                .setParameter("minutes", minutesDelayed)
                .setParameter("now", Timestamp.from(now))
                .executeUpdate();
    }

    public List<DelayClassificationEntity> findRecent(int limit) {
        return getEntityManager()
                .createQuery("SELECT d FROM DelayClassificationEntity d ORDER BY d.classifiedAt DESC", DelayClassificationEntity.class)
                .setMaxResults(Math.max(1, Math.min(limit, 200)))
                .getResultList();
    }
}
