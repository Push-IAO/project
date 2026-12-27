package com.tomato.repositories;

import com.tomato.entities.OrderEntity;
import com.tomato.entities.OrderStatus;
import com.tomato.entities.PaymentStatus;
import io.quarkus.hibernate.orm.panache.PanacheRepositoryBase;
import jakarta.enterprise.context.ApplicationScoped;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@ApplicationScoped
public class OrderRepository implements PanacheRepositoryBase<OrderEntity, UUID> {

    public record OrderDispatchSummary(
            UUID id,
            OrderStatus status,
            UUID riderId,
            double pickupLat,
            double pickupLng,
            double dropoffLat,
            double dropoffLng
    ) {
    }

    public record ActiveRiderOrder(
            UUID id,
            OrderStatus status,
            PaymentStatus paymentStatus,
            double pickupLat,
            double pickupLng,
            double dropoffLat,
            double dropoffLng
    ) {
    }

    public record OrderSupportProjection(
            UUID orderId,
            UUID customerId,
            UUID restaurantId,
            String restaurantName,
            UUID riderId,
            OrderStatus status,
            PaymentStatus paymentStatus,
            BigDecimal total,
            double pickupLat,
            double pickupLng,
            double dropoffLat,
            double dropoffLng,
            String cancelReason,
            Instant placedAt,
            Instant paidAt,
            Instant acceptedAt,
            Instant readyAt,
            Instant assignedAt,
            Instant pickedUpAt,
            Instant deliveredAt,
            Instant cancelledAt,
            Instant updatedAt
    ) {
    }

    // Single JOIN FETCH query avoids N+1 loading when returning full order details.
    public Optional<OrderEntity> findDetailById(UUID orderId) {
        return getEntityManager()
                .createQuery("SELECT DISTINCT o FROM OrderEntity o LEFT JOIN FETCH o.items WHERE o.id = :id", OrderEntity.class)
                .setParameter("id", orderId)
                .getResultStream()
                .findFirst();
    }

    public Optional<OrderDispatchSummary> findDispatchSummary(UUID orderId) {
        return getEntityManager()
                .createQuery("""
                        SELECT o.id, o.status, o.riderId, o.pickupLat, o.pickupLng, o.dropoffLat, o.dropoffLng
                        FROM OrderEntity o
                        WHERE o.id = :id
                        """, Object[].class)
                .setParameter("id", orderId)
                .getResultStream()
                .findFirst()
                .map(row -> new OrderDispatchSummary(
                        (UUID) row[0], (OrderStatus) row[1], (UUID) row[2],
                        (Double) row[3], (Double) row[4], (Double) row[5], (Double) row[6]
                ));
    }

    // Single embedded SQL joining orders + restaurants for AI support & delay classification.
    public Optional<OrderSupportProjection> findSupportProjection(UUID orderId) {
        return getEntityManager().createNativeQuery("""
                        SELECT o.id, o.customer_id, o.restaurant_id, r.name, o.rider_id,
                               o.status, o.payment_status, o.total,
                               o.pickup_lat, o.pickup_lng, o.dropoff_lat, o.dropoff_lng,
                               o.cancel_reason, o.placed_at, o.paid_at, o.accepted_at,
                               o.ready_at, o.assigned_at, o.picked_up_at, o.delivered_at,
                               o.cancelled_at, o.updated_at
                        FROM orders o
                        JOIN restaurants r ON r.id = o.restaurant_id
                        WHERE o.id = :id
                        """, Object[].class)
                .setParameter("id", orderId)
                .getResultStream()
                .findFirst()
                .map(row -> new OrderSupportProjection(
                        (UUID) row[0],
                        (UUID) row[1],
                        (UUID) row[2],
                        (String) row[3],
                        (UUID) row[4],
                        OrderStatus.valueOf((String) row[5]),
                        PaymentStatus.valueOf((String) row[6]),
                        (BigDecimal) row[7],
                        ((Number) row[8]).doubleValue(),
                        ((Number) row[9]).doubleValue(),
                        ((Number) row[10]).doubleValue(),
                        ((Number) row[11]).doubleValue(),
                        (String) row[12],
                        toInstant(row[13]),
                        toInstant(row[14]),
                        toInstant(row[15]),
                        toInstant(row[16]),
                        toInstant(row[17]),
                        toInstant(row[18]),
                        toInstant(row[19]),
                        toInstant(row[20]),
                        toInstant(row[21])
                ));
    }

    public List<ActiveRiderOrder> findActiveOrdersByRider(UUID riderId) {
        return getEntityManager()
                .createQuery("""
                        SELECT o.id, o.status, o.paymentStatus, o.pickupLat, o.pickupLng, o.dropoffLat, o.dropoffLng
                        FROM OrderEntity o
                        WHERE o.riderId = :riderId AND o.status IN ('READY', 'PICKED_UP')
                        """, Object[].class)
                .setParameter("riderId", riderId)
                .getResultStream()
                .map(row -> new ActiveRiderOrder(
                        (UUID) row[0], (OrderStatus) row[1], (PaymentStatus) row[2],
                        (Double) row[3], (Double) row[4], (Double) row[5], (Double) row[6]
                ))
                .toList();
    }

    // Double-barrier guard: guarantees no two riders can ever be assigned to the same order.
    public boolean atomicAssignRider(UUID orderId, UUID riderId, Instant now) {
        return atomicAssignRider(orderId, riderId, null, BigDecimal.ONE, now);
    }

    public boolean atomicAssignRider(UUID orderId, UUID riderId, UUID batchGroupId, BigDecimal surgeMultiplier, Instant now) {
        int updated = getEntityManager().createNativeStatement("""
                        UPDATE orders
                        SET rider_id = :riderId,
                            batch_group_id = COALESCE(:batchGroupId, batch_group_id),
                            surge_multiplier = :surgeMultiplier,
                            assigned_at = :now,
                            updated_at = :now,
                            version = version + 1
                        WHERE id = :orderId AND rider_id IS NULL AND status = 'READY'
                        """)
                .setParameter("riderId", riderId)
                .setParameter("batchGroupId", batchGroupId)
                .setParameter("surgeMultiplier", surgeMultiplier != null ? surgeMultiplier : BigDecimal.ONE)
                .setParameter("orderId", orderId)
                .setParameter("now", Timestamp.from(now))
                .execute();
        return updated == 1;
    }

    // Propagates batch_group_id onto the rider's paired active order when a 2-order batch is accepted.
    public int assignBatchGroupToRiderActiveOrders(UUID riderId, UUID batchGroupId) {
        if (batchGroupId == null) {
            return 0;
        }
        return getEntityManager().createNativeStatement("""
                        UPDATE orders
                        SET batch_group_id = :batchGroupId
                        WHERE rider_id = :riderId
                          AND status IN ('READY', 'PICKED_UP')
                          AND batch_group_id IS NULL
                        """)
                .setParameter("batchGroupId", batchGroupId)
                .setParameter("riderId", riderId)
                .execute();
    }

    public record OrderPaymentView(UUID id, OrderStatus status, UUID riderId, BigDecimal total, PaymentStatus paymentStatus) {
    }

    // Minimal projection for fast payment webhook validation (1 SELECT).
    public Optional<OrderPaymentView> findPaymentView(UUID orderId) {
        return getEntityManager()
                .createQuery("SELECT o.id, o.status, o.riderId, o.total, o.paymentStatus FROM OrderEntity o WHERE o.id = :id", Object[].class)
                .setParameter("id", orderId)
                .getResultStream()
                .findFirst()
                .map(row -> new OrderPaymentView(
                        (UUID) row[0], (OrderStatus) row[1], (UUID) row[2], (BigDecimal) row[3], (PaymentStatus) row[4]
                ));
    }

    public boolean atomicMarkPaymentSucceeded(UUID orderId, Instant now) {
        int updated = getEntityManager().createNativeStatement("""
                        UPDATE orders
                        SET payment_status = 'SUCCEEDED',
                            paid_at = COALESCE(paid_at, :now),
                            status = CASE WHEN status = 'PLACED' THEN 'ACCEPTED' ELSE status END,
                            accepted_at = CASE WHEN status = 'PLACED' THEN COALESCE(accepted_at, :now) ELSE accepted_at END,
                            updated_at = :now,
                            version = version + 1
                        WHERE id = :orderId AND payment_status <> 'SUCCEEDED'
                        """)
                .setParameter("orderId", orderId)
                .setParameter("now", Timestamp.from(now))
                .execute();
        return updated == 1;
    }

    public record StuckOrderRef(UUID id, Instant readyAt) {
    }

    // Reconciler query: finds READY orders within the active age window stranded with no rider and no unexpired PENDING offer.
    public List<StuckOrderRef> findStuckReadyOrders(Instant readyAfter, Instant readyBefore, Instant now, int limit) {
        List<Object[]> rows = getEntityManager().createNativeQuery("""
                        SELECT o.id, COALESCE(o.ready_at, o.updated_at)
                        FROM orders o
                        WHERE o.status = 'READY'
                          AND o.rider_id IS NULL
                          AND COALESCE(o.ready_at, o.updated_at) > :readyAfter
                          AND COALESCE(o.ready_at, o.updated_at) <= :readyBefore
                          AND NOT EXISTS (
                              SELECT 1 FROM dispatch_offers d
                              WHERE d.order_id = o.id
                                AND d.status = 'PENDING'
                                AND d.expires_at > :now
                          )
                        ORDER BY COALESCE(o.ready_at, o.updated_at) ASC
                        LIMIT :lim
                        """, Object[].class)
                .setParameter("readyAfter", Timestamp.from(readyAfter))
                .setParameter("readyBefore", Timestamp.from(readyBefore))
                .setParameter("now", Timestamp.from(now))
                .setParameter("lim", Math.max(1, limit))
                .getResultList();
        return rows.stream()
                .map(row -> new StuckOrderRef((UUID) row[0], toInstant(row[1])))
                .toList();
    }

    private static Instant toInstant(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof Timestamp ts) {
            return ts.toInstant();
        }
        if (value instanceof OffsetDateTime odt) {
            return odt.toInstant();
        }
        return Instant.parse(value.toString());
    }
}
