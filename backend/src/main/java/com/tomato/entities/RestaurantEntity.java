package com.tomato.entities;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "restaurants")
public class RestaurantEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    public UUID id;

    @Column(name = "name", nullable = false)
    public String name;

    @Column(name = "lat", nullable = false)
    public double lat;

    @Column(name = "lng", nullable = false)
    public double lng;

    @Column(name = "created_at", nullable = false, updatable = false)
    public Instant createdAt;
}
