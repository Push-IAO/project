package com.tomato.repositories;

import com.tomato.entities.RiderEntity;
import io.quarkus.hibernate.orm.panache.PanacheRepositoryBase;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.persistence.Query;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@ApplicationScoped
public class RiderRepository implements PanacheRepositoryBase<RiderEntity, UUID> {

    public record RiderCapacityView(UUID id, int capacity, int activeOrders, boolean online) {
    }

    public record RiderLocationSnapshot(UUID id, double lat, double lng, Instant lastSeenAt) {
    }

    public Optional<RiderCapacityView> findCapacityView(UUID riderId) {
        Object[] row = (Object[]) getEntityManager()
                .createQuery("SELECT r.id, r.capacity, r.activeOrders, r.online FROM RiderEntity r WHERE r.id = :id")
                .setParameter("id", riderId)
                .getResultStream()
                .findFirst()
                .orElse(null);
        if (row == null) {
            return Optional.empty();
        }
        return Optional.of(new RiderCapacityView((UUID) row[0], (Integer) row[1], (Integer) row[2], (Boolean) row[3]));
    }

    // Atomic capacity guard: prevents exceeding rider capacity under parallel offer accepts.
    public boolean atomicIncrementActiveOrders(UUID riderId) {
        int updated = getEntityManager().createNativeQuery("""
                        UPDATE riders
                        SET active_orders = active_orders + 1, version = version + 1
                        WHERE id = :id AND active_orders < capacity
                        """)
                .setParameter("id", riderId)
                .executeUpdate();
        return updated == 1;
    }

    public int atomicDecrementActiveOrders(UUID riderId) {
        Object result = getEntityManager().createNativeQuery("""
                        UPDATE riders
                        SET active_orders = GREATEST(active_orders - 1, 0), version = version + 1
                        WHERE id = :id
                        RETURNING active_orders
                        """)
                .setParameter("id", riderId)
                .getResultStream()
                .findFirst()
                .orElse(0);
        return ((Number) result).intValue();
    }

    public int batchSetOnline(Collection<UUID> riderIds, boolean online) {
        if (riderIds == null || riderIds.isEmpty()) {
            return 0;
        }
        return getEntityManager()
                .createQuery("UPDATE RiderEntity r SET r.online = :online WHERE r.id IN :ids")
                .setParameter("online", online)
                .setParameter("ids", riderIds)
                .executeUpdate();
    }

    // Single round-trip batch update via PostgreSQL unnest() for periodic dirty location flushes.
    public int batchUpdateLastLocations(List<RiderLocationSnapshot> snapshots) {
        if (snapshots == null || snapshots.isEmpty()) {
            return 0;
        }
        int n = snapshots.size();
        UUID[] ids = new UUID[n];
        double[] lats = new double[n];
        double[] lngs = new double[n];
        java.sql.Timestamp[] times = new java.sql.Timestamp[n];
        for (int i = 0; i < n; i++) {
            RiderLocationSnapshot s = snapshots.get(i);
            ids[i] = s.id();
            lats[i] = s.lat();
            lngs[i] = s.lng();
            times[i] = java.sql.Timestamp.from(s.lastSeenAt());
        }
        Query query = getEntityManager().createNativeQuery("""
                UPDATE riders r
                SET online = TRUE,
                    last_lat = v.lat,
                    last_lng = v.lng,
                    last_seen_at = v.last_seen_at
                FROM unnest(CAST(:ids AS uuid[]), CAST(:lats AS double precision[]), CAST(:lngs AS double precision[]), CAST(:times AS timestamptz[]))
                     AS v(id, lat, lng, last_seen_at)
                WHERE r.id = v.id
                """);
        query.setParameter("ids", ids);
        query.setParameter("lats", lats);
        query.setParameter("lngs", lngs);
        query.setParameter("times", times);
        return query.executeUpdate();
    }

    public void persistBatch(List<RiderEntity> riders) {
        if (!riders.isEmpty()) {
            persist(riders);
        }
    }
}
