package com.tomato.repositories;

import com.tomato.entities.RiderEntity;
import io.quarkus.hibernate.orm.panache.PanacheRepositoryBase;
import jakarta.enterprise.context.ApplicationScoped;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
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
        return getEntityManager()
                .createQuery("SELECT r.id, r.capacity, r.activeOrders, r.online FROM RiderEntity r WHERE r.id = :id", Object[].class)
                .setParameter("id", riderId)
                .getResultStream()
                .findFirst()
                .map(row -> new RiderCapacityView((UUID) row[0], (Integer) row[1], (Integer) row[2], (Boolean) row[3]));
    }

    // Atomic capacity guard: prevents exceeding rider capacity under parallel offer accepts.
    public boolean atomicIncrementActiveOrders(UUID riderId) {
        int updated = getEntityManager().createNativeStatement("""
                        UPDATE riders
                        SET active_orders = active_orders + 1, version = version + 1
                        WHERE id = :id AND active_orders < capacity
                        """)
                .setParameter("id", riderId)
                .execute();
        return updated == 1;
    }

    public int atomicDecrementActiveOrders(UUID riderId) {
        return getEntityManager().createNativeQuery("""
                        UPDATE riders
                        SET active_orders = GREATEST(active_orders - 1, 0), version = version + 1
                        WHERE id = :id
                        RETURNING active_orders
                        """, Integer.class)
                .setParameter("id", riderId)
                .getResultStream()
                .findFirst()
                .orElse(0);
    }

    public int batchSetOnline(Collection<UUID> riderIds, boolean online) {
        if (riderIds == null || riderIds.isEmpty()) {
            return 0;
        }
        return getEntityManager()
                .createStatement("UPDATE RiderEntity r SET r.online = :online WHERE r.id IN :ids")
                .setParameter("online", online)
                .setParameter("ids", riderIds)
                .execute();
    }

    // Single round-trip batch update via PostgreSQL unnest() using JDBC Connection.createArrayOf().
    public int batchUpdateLastLocations(List<RiderLocationSnapshot> snapshots) {
        if (snapshots == null || snapshots.isEmpty()) {
            return 0;
        }
        int n = snapshots.size();
        UUID[] ids = new UUID[n];
        Double[] lats = new Double[n];
        Double[] lngs = new Double[n];
        Timestamp[] times = new Timestamp[n];
        for (int i = 0; i < n; i++) {
            RiderLocationSnapshot s = snapshots.get(i);
            ids[i] = s.id();
            lats[i] = s.lat();
            lngs[i] = s.lng();
            times[i] = Timestamp.from(s.lastSeenAt());
        }
        return getEntityManager().callWithConnection((Connection conn) -> {
            Array idArr = conn.createArrayOf("uuid", ids);
            Array latArr = conn.createArrayOf("float8", lats);
            Array lngArr = conn.createArrayOf("float8", lngs);
            Array timeArr = conn.createArrayOf("timestamptz", times);
            try (PreparedStatement ps = conn.prepareStatement("""
                    UPDATE riders r
                    SET online = TRUE,
                        last_lat = v.lat,
                        last_lng = v.lng,
                        last_seen_at = v.last_seen_at
                    FROM unnest(?, ?, ?, ?) AS v(id, lat, lng, last_seen_at)
                    WHERE r.id = v.id
                    """)) {
                ps.setArray(1, idArr);
                ps.setArray(2, latArr);
                ps.setArray(3, lngArr);
                ps.setArray(4, timeArr);
                return ps.executeUpdate();
            } finally {
                idArr.free();
                latArr.free();
                lngArr.free();
                timeArr.free();
            }
        });
    }

    public void persistBatch(List<RiderEntity> riders) {
        if (!riders.isEmpty()) {
            persist(riders);
        }
    }
}
