-- Bonus features: route batching (2 orders on 1 route) and surge-aware assignment metadata.

ALTER TABLE orders
    ADD COLUMN IF NOT EXISTS batch_group_id   UUID,
    ADD COLUMN IF NOT EXISTS surge_multiplier NUMERIC(4, 2) NOT NULL DEFAULT 1.00;

ALTER TABLE dispatch_offers
    ADD COLUMN IF NOT EXISTS batch_group_id   UUID,
    ADD COLUMN IF NOT EXISTS route_detour_km  DOUBLE PRECISION NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS surge_multiplier NUMERIC(4, 2) NOT NULL DEFAULT 1.00;

CREATE INDEX IF NOT EXISTS idx_orders_batch_group ON orders (batch_group_id) WHERE batch_group_id IS NOT NULL;
