-- Tomato Dispatch initial schema (UUIDv7 application-assigned keys for JDBC insert batching)

CREATE TABLE actors (
    id            UUID PRIMARY KEY,
    email         VARCHAR(255) UNIQUE,
    password_hash VARCHAR(255),
    role          VARCHAR(32) NOT NULL CHECK (role IN ('CUSTOMER', 'RESTAURANT', 'RIDER', 'ADMIN')),
    display_name  VARCHAR(255) NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE restaurants (
    id         UUID PRIMARY KEY REFERENCES actors (id) ON DELETE CASCADE,
    name       VARCHAR(255) NOT NULL,
    lat        DOUBLE PRECISION NOT NULL CHECK (lat BETWEEN -90 AND 90),
    lng        DOUBLE PRECISION NOT NULL CHECK (lng BETWEEN -180 AND 180),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE riders (
    id            UUID PRIMARY KEY REFERENCES actors (id) ON DELETE CASCADE,
    capacity      INT NOT NULL CHECK (capacity > 0),
    active_orders INT NOT NULL DEFAULT 0 CHECK (active_orders >= 0 AND active_orders <= capacity),
    online        BOOLEAN NOT NULL DEFAULT FALSE,
    last_lat      DOUBLE PRECISION,
    last_lng      DOUBLE PRECISION,
    last_seen_at  TIMESTAMPTZ,
    version       BIGINT NOT NULL DEFAULT 0
);

CREATE TABLE orders (
    id             UUID PRIMARY KEY,
    customer_id    UUID NOT NULL REFERENCES actors (id),
    restaurant_id  UUID NOT NULL REFERENCES restaurants (id),
    rider_id       UUID REFERENCES riders (id),
    status         VARCHAR(32) NOT NULL CHECK (status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED')),
    payment_status VARCHAR(32) NOT NULL DEFAULT 'PENDING' CHECK (payment_status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    total          NUMERIC(12, 2) NOT NULL CHECK (total >= 0),
    pickup_lat     DOUBLE PRECISION NOT NULL CHECK (pickup_lat BETWEEN -90 AND 90),
    pickup_lng     DOUBLE PRECISION NOT NULL CHECK (pickup_lng BETWEEN -180 AND 180),
    dropoff_lat    DOUBLE PRECISION NOT NULL CHECK (dropoff_lat BETWEEN -90 AND 90),
    dropoff_lng    DOUBLE PRECISION NOT NULL CHECK (dropoff_lng BETWEEN -180 AND 180),
    cancel_reason  TEXT,
    placed_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    paid_at        TIMESTAMPTZ,
    accepted_at    TIMESTAMPTZ,
    ready_at       TIMESTAMPTZ,
    assigned_at    TIMESTAMPTZ,
    picked_up_at   TIMESTAMPTZ,
    delivered_at   TIMESTAMPTZ,
    cancelled_at   TIMESTAMPTZ,
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    version        BIGINT NOT NULL DEFAULT 0
);

CREATE INDEX idx_orders_status_placed ON orders (status, placed_at);
CREATE INDEX idx_orders_rider_status ON orders (rider_id, status) WHERE rider_id IS NOT NULL;
CREATE INDEX idx_orders_customer_placed ON orders (customer_id, placed_at DESC);
CREATE INDEX idx_orders_restaurant_status ON orders (restaurant_id, status);

CREATE TABLE order_items (
    id         UUID PRIMARY KEY,
    order_id   UUID NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    name       VARCHAR(255) NOT NULL,
    quantity   INT NOT NULL CHECK (quantity > 0),
    unit_price NUMERIC(12, 2) NOT NULL CHECK (unit_price >= 0),
    line_total NUMERIC(12, 2) NOT NULL CHECK (line_total >= 0)
);

CREATE INDEX idx_order_items_order ON order_items (order_id);

CREATE TABLE order_status_history (
    id          UUID PRIMARY KEY,
    order_id    UUID NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    from_status VARCHAR(32),
    to_status   VARCHAR(32) NOT NULL CHECK (to_status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED')),
    actor_id    UUID,
    actor_role  VARCHAR(32),
    reason      TEXT,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_order_history_order_created ON order_status_history (order_id, created_at);

CREATE TABLE dispatch_offers (
    id           UUID PRIMARY KEY,
    order_id     UUID NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    rider_id     UUID NOT NULL REFERENCES riders (id),
    status       VARCHAR(32) NOT NULL CHECK (status IN ('PENDING', 'ACCEPTED', 'DECLINED', 'EXPIRED', 'CANCELLED')),
    distance_km  DOUBLE PRECISION NOT NULL DEFAULT 0,
    expires_at   TIMESTAMPTZ NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    responded_at TIMESTAMPTZ
);

-- Guarantees at most one active pending offer per (order, rider) and at most one accepted rider per order.
CREATE UNIQUE INDEX uq_dispatch_offer_pending_pair ON dispatch_offers (order_id, rider_id) WHERE status = 'PENDING';
CREATE UNIQUE INDEX uq_dispatch_offer_accepted_order ON dispatch_offers (order_id) WHERE status = 'ACCEPTED';
CREATE INDEX idx_dispatch_offers_rider_pending ON dispatch_offers (rider_id, status, expires_at);
CREATE INDEX idx_dispatch_offers_order_status ON dispatch_offers (order_id, status);

CREATE TABLE idempotency_keys (
    id              UUID PRIMARY KEY,
    actor_id        UUID NOT NULL,
    idempotency_key VARCHAR(255) NOT NULL,
    request_hash    CHAR(64) NOT NULL,
    order_id        UUID NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (actor_id, idempotency_key)
);

CREATE TABLE payment_events (
    id                  UUID PRIMARY KEY,
    event_id            VARCHAR(255) NOT NULL UNIQUE,
    event_type          VARCHAR(128) NOT NULL,
    order_id            UUID REFERENCES orders (id) ON DELETE SET NULL,
    amount              NUMERIC(12, 2),
    signature_timestamp BIGINT NOT NULL,
    payload_json        TEXT NOT NULL,
    status              VARCHAR(32) NOT NULL,
    processed_at        TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE delay_classifications (
    id              UUID PRIMARY KEY,
    order_id        UUID NOT NULL UNIQUE REFERENCES orders (id) ON DELETE CASCADE,
    reason_code     VARCHAR(64) NOT NULL,
    explanation     TEXT NOT NULL,
    minutes_delayed DOUBLE PRECISION NOT NULL DEFAULT 0,
    classified_at   TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_delay_classifications_time ON delay_classifications (classified_at DESC);
