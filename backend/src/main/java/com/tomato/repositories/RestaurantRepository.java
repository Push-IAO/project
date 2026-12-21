package com.tomato.repositories;

import com.tomato.entities.RestaurantEntity;
import io.quarkus.hibernate.orm.panache.PanacheRepositoryBase;
import jakarta.enterprise.context.ApplicationScoped;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@ApplicationScoped
public class RestaurantRepository implements PanacheRepositoryBase<RestaurantEntity, UUID> {

    public record RestaurantCoords(UUID id, String name, double lat, double lng) {
    }

    // Projection avoids loading unused columns when creating orders or enriching dispatch payloads.
    public Optional<RestaurantCoords> findCoordsById(UUID id) {
        Object[] row = (Object[]) getEntityManager()
                .createQuery("SELECT r.id, r.name, r.lat, r.lng FROM RestaurantEntity r WHERE r.id = :id")
                .setParameter("id", id)
                .getResultStream()
                .findFirst()
                .orElse(null);
        if (row == null) {
            return Optional.empty();
        }
        return Optional.of(new RestaurantCoords((UUID) row[0], (String) row[1], (Double) row[2], (Double) row[3]));
    }

    public void persistBatch(List<RestaurantEntity> restaurants) {
        if (!restaurants.isEmpty()) {
            persist(restaurants);
        }
    }
}
