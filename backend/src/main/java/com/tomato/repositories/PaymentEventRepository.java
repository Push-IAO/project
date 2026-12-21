package com.tomato.repositories;

import com.tomato.entities.PaymentEventEntity;
import io.quarkus.hibernate.orm.panache.PanacheRepositoryBase;
import jakarta.enterprise.context.ApplicationScoped;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

@ApplicationScoped
public class PaymentEventRepository implements PanacheRepositoryBase<PaymentEventEntity, UUID> {

    // Database-level deduplication for signed payment webhooks.
    public boolean insertIfAbsent(
            UUID id,
            String eventId,
            String eventType,
            UUID orderId,
            BigDecimal amount,
            long signatureTimestamp,
            String payloadJson,
            String status,
            Instant processedAt
    ) {
        int inserted = getEntityManager().createNativeQuery("""
                        INSERT INTO payment_events
                            (id, event_id, event_type, order_id, amount, signature_timestamp, payload_json, status, processed_at)
                        VALUES
                            (:id, :eventId, :eventType, :orderId, :amount, :sigTs, :payload, :status, :processedAt)
                        ON CONFLICT (event_id) DO NOTHING
                        """)
                .setParameter("id", id)
                .setParameter("eventId", eventId)
                .setParameter("eventType", eventType)
                .setParameter("orderId", orderId)
                .setParameter("amount", amount)
                .setParameter("sigTs", signatureTimestamp)
                .setParameter("payload", payloadJson)
                .setParameter("status", status)
                .setParameter("processedAt", Timestamp.from(processedAt))
                .executeUpdate();
        return inserted == 1;
    }

    public int updateStatusByEventId(String eventId, String status) {
        return getEntityManager()
                .createQuery("UPDATE PaymentEventEntity p SET p.status = :status WHERE p.eventId = :eventId")
                .setParameter("status", status)
                .setParameter("eventId", eventId)
                .executeUpdate();
    }
}
