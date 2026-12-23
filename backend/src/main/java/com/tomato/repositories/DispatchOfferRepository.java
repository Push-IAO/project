package com.tomato.repositories;

import com.tomato.entities.DispatchOfferEntity;
import io.quarkus.hibernate.orm.panache.PanacheRepositoryBase;
import jakarta.enterprise.context.ApplicationScoped;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@ApplicationScoped
public class DispatchOfferRepository implements PanacheRepositoryBase<DispatchOfferEntity, UUID> {

    public record OfferStats(int totalOffers, int expiredOffers, int declinedOffers, int pendingOffers) {
    }

    public List<DispatchOfferEntity> findActiveOffersForRider(UUID riderId, Instant now) {
        return getEntityManager()
                .createQuery("""
                        SELECT d FROM DispatchOfferEntity d
                        WHERE d.riderId = :riderId AND d.status = 'PENDING' AND d.expiresAt > :now
                        ORDER BY d.expiresAt ASC
                        """, DispatchOfferEntity.class)
                .setParameter("riderId", riderId)
                .setParameter("now", now)
                .getResultList();
    }

    public record PendingOfferMeta(UUID orderId, UUID batchGroupId, double routeDetourKm, java.math.BigDecimal surgeMultiplier) {
    }

    public Optional<PendingOfferMeta> findPendingOfferMetaForRider(UUID offerId, UUID riderId, Instant now) {
        return getEntityManager()
                .createQuery("""
                        SELECT d.orderId, d.batchGroupId, d.routeDetourKm, d.surgeMultiplier
                        FROM DispatchOfferEntity d
                        WHERE d.id = :offerId
                          AND d.riderId = :riderId
                          AND d.status = 'PENDING'
                          AND d.expiresAt > :now
                        """, Object[].class)
                .setParameter("offerId", offerId)
                .setParameter("riderId", riderId)
                .setParameter("now", now)
                .getResultStream()
                .findFirst()
                .map(row -> new PendingOfferMeta(
                        (UUID) row[0],
                        (UUID) row[1],
                        row[2] != null ? ((Number) row[2]).doubleValue() : 0.0,
                        row[3] != null ? (java.math.BigDecimal) row[3] : java.math.BigDecimal.ONE
                ));
    }

    public Optional<UUID> findPendingOrderIdForRider(UUID offerId, UUID riderId, Instant now) {
        return getEntityManager()
                .createQuery("""
                        SELECT d.orderId FROM DispatchOfferEntity d
                        WHERE d.id = :offerId
                          AND d.riderId = :riderId
                          AND d.status = 'PENDING'
                          AND d.expiresAt > :now
                        """, UUID.class)
                .setParameter("offerId", offerId)
                .setParameter("riderId", riderId)
                .setParameter("now", now)
                .getResultStream()
                .findFirst();
    }

    // Single round-trip atomic acceptance checking ownership, PENDING state, and 30s expiry.
    public Optional<UUID> atomicAcceptOffer(UUID offerId, UUID riderId, Instant now) {
        return getEntityManager().createNativeQuery("""
                        UPDATE dispatch_offers
                        SET status = 'ACCEPTED', responded_at = :now
                        WHERE id = :offerId
                          AND rider_id = :riderId
                          AND status = 'PENDING'
                          AND expires_at > :now
                        RETURNING order_id
                        """, UUID.class)
                .setParameter("offerId", offerId)
                .setParameter("riderId", riderId)
                .setParameter("now", Timestamp.from(now))
                .getResultStream()
                .findFirst();
    }

    public Optional<UUID> atomicDeclineOffer(UUID offerId, UUID riderId, Instant now) {
        return getEntityManager().createNativeQuery("""
                        UPDATE dispatch_offers
                        SET status = 'DECLINED', responded_at = :now
                        WHERE id = :offerId
                          AND rider_id = :riderId
                          AND status = 'PENDING'
                        RETURNING order_id
                        """, UUID.class)
                .setParameter("offerId", offerId)
                .setParameter("riderId", riderId)
                .setParameter("now", Timestamp.from(now))
                .getResultStream()
                .findFirst();
    }

    public record OfferRiderRef(UUID offerId, UUID riderId) {
    }

    public List<OfferRiderRef> cancelOtherPendingOffersReturningRefs(UUID orderId, UUID acceptedOfferId, Instant now) {
        List<Object[]> rows = getEntityManager().createNativeQuery("""
                        UPDATE dispatch_offers
                        SET status = 'CANCELLED', responded_at = :now
                        WHERE order_id = :orderId AND id <> :acceptedOfferId AND status = 'PENDING'
                        RETURNING id, rider_id
                        """, Object[].class)
                .setParameter("orderId", orderId)
                .setParameter("acceptedOfferId", acceptedOfferId)
                .setParameter("now", Timestamp.from(now))
                .getResultList();
        return rows.stream()
                .map(r -> new OfferRiderRef((UUID) r[0], (UUID) r[1]))
                .toList();
    }

    public List<OfferRiderRef> cancelAllPendingOffersReturningRefs(UUID orderId, Instant now) {
        List<Object[]> rows = getEntityManager().createNativeQuery("""
                        UPDATE dispatch_offers
                        SET status = 'CANCELLED', responded_at = :now
                        WHERE order_id = :orderId AND status = 'PENDING'
                        RETURNING id, rider_id
                        """, Object[].class)
                .setParameter("orderId", orderId)
                .setParameter("now", Timestamp.from(now))
                .getResultList();
        return rows.stream()
                .map(r -> new OfferRiderRef((UUID) r[0], (UUID) r[1]))
                .toList();
    }

    public record ExpiredOfferRef(UUID offerId, UUID orderId, UUID riderId) {
    }

    // Batch expire timed-out offers in one UPDATE statement.
    public int batchExpireOffers(Collection<UUID> offerIds, Instant now) {
        if (offerIds == null || offerIds.isEmpty()) {
            return 0;
        }
        return getEntityManager()
                .createStatement("""
                        UPDATE DispatchOfferEntity d
                        SET d.status = 'EXPIRED', d.respondedAt = :now
                        WHERE d.id IN :ids AND d.status = 'PENDING'
                        """)
                .setParameter("now", now)
                .setParameter("ids", offerIds)
                .execute();
    }

    // Reconciler safety net: expires PENDING offers whose expires_at passed even if Redis lost their deadline.
    public List<ExpiredOfferRef> expireStalePendingOffersReturningRefs(Instant now, int limit) {
        List<Object[]> rows = getEntityManager().createNativeQuery("""
                        WITH stale AS (
                            SELECT id FROM dispatch_offers
                            WHERE status = 'PENDING' AND expires_at <= :now
                            ORDER BY expires_at ASC
                            LIMIT :lim
                            FOR UPDATE SKIP LOCKED
                        )
                        UPDATE dispatch_offers d
                        SET status = 'EXPIRED', responded_at = :now
                        FROM stale
                        WHERE d.id = stale.id
                        RETURNING d.id, d.order_id, d.rider_id
                        """, Object[].class)
                .setParameter("now", Timestamp.from(now))
                .setParameter("lim", Math.max(1, limit))
                .getResultList();
        return rows.stream()
                .map(r -> new ExpiredOfferRef((UUID) r[0], (UUID) r[1], (UUID) r[2]))
                .toList();
    }

    // Single aggregate query powering ops delay classification and AI support tool.
    public OfferStats findStatsByOrderId(UUID orderId) {
        Object[] row = getEntityManager().createNativeQuery("""
                        SELECT COUNT(*),
                               COUNT(*) FILTER (WHERE status = 'EXPIRED'),
                               COUNT(*) FILTER (WHERE status = 'DECLINED'),
                               COUNT(*) FILTER (WHERE status = 'PENDING')
                        FROM dispatch_offers
                        WHERE order_id = :orderId
                        """, Object[].class)
                .setParameter("orderId", orderId)
                .getSingleResult();
        return new OfferStats(
                ((Number) row[0]).intValue(),
                ((Number) row[1]).intValue(),
                ((Number) row[2]).intValue(),
                ((Number) row[3]).intValue()
        );
    }

    public boolean insertPendingOfferIfAbsent(DispatchOfferEntity offer) {
        int inserted = getEntityManager().createNativeStatement("""
                        INSERT INTO dispatch_offers
                            (id, order_id, rider_id, status, distance_km, batch_group_id, route_detour_km, surge_multiplier, expires_at, created_at)
                        VALUES
                            (:id, :orderId, :riderId, 'PENDING', :distanceKm, :batchGroupId, :routeDetourKm, :surgeMultiplier, :expiresAt, :createdAt)
                        ON CONFLICT (order_id) WHERE status = 'PENDING' DO NOTHING
                        """)
                .setParameter("id", offer.id)
                .setParameter("orderId", offer.orderId)
                .setParameter("riderId", offer.riderId)
                .setParameter("distanceKm", offer.distanceKm)
                .setParameter("batchGroupId", offer.batchGroupId)
                .setParameter("routeDetourKm", offer.routeDetourKm)
                .setParameter("surgeMultiplier", offer.surgeMultiplier != null ? offer.surgeMultiplier : java.math.BigDecimal.ONE)
                .setParameter("expiresAt", Timestamp.from(offer.expiresAt))
                .setParameter("createdAt", Timestamp.from(offer.createdAt))
                .execute();
        return inserted == 1;
    }
}
