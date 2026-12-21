package com.tomato.entities;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "riders")
public class RiderEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    public UUID id;

    @Column(name = "capacity", nullable = false)
    public int capacity;

    @Column(name = "active_orders", nullable = false)
    public int activeOrders;

    @Column(name = "online", nullable = false)
    public boolean online;

    @Column(name = "last_lat")
    public Double lastLat;

    @Column(name = "last_lng")
    public Double lastLng;

    @Column(name = "last_seen_at")
    public Instant lastSeenAt;

    @Version
    @Column(name = "version", nullable = false)
    public long version;
}
