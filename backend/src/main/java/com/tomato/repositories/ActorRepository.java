package com.tomato.repositories;

import com.tomato.entities.ActorEntity;
import io.quarkus.hibernate.orm.panache.PanacheRepositoryBase;
import jakarta.enterprise.context.ApplicationScoped;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@ApplicationScoped
public class ActorRepository implements PanacheRepositoryBase<ActorEntity, UUID> {

    public Optional<ActorEntity> findByEmail(String email) {
        return find("lower(email) = lower(?1)", email).firstResultOptional();
    }

    public boolean existsByEmail(String email) {
        return count("lower(email) = lower(?1)", email) > 0;
    }

    public void persistBatch(List<ActorEntity> actors) {
        if (!actors.isEmpty()) {
            persist(actors);
        }
    }
}
