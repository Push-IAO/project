package com.tomato.repositories;

import com.tomato.entities.OrderStatusHistoryEntity;
import io.quarkus.hibernate.orm.panache.PanacheRepositoryBase;
import jakarta.enterprise.context.ApplicationScoped;

import java.util.List;
import java.util.UUID;

@ApplicationScoped
public class OrderStatusHistoryRepository implements PanacheRepositoryBase<OrderStatusHistoryEntity, UUID> {

    public List<OrderStatusHistoryEntity> findByOrderId(UUID orderId) {
        return list("orderId = ?1 ORDER BY createdAt ASC", orderId);
    }
}
