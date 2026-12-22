-- Cancel any older duplicate PENDING offers before enforcing the single-live-offer invariant.
WITH ranked AS (
    SELECT id,
           ROW_NUMBER() OVER (PARTITION BY order_id ORDER BY created_at DESC, id DESC) AS rn
    FROM dispatch_offers
    WHERE status = 'PENDING'
)
UPDATE dispatch_offers d
SET status = 'CANCELLED', responded_at = NOW()
FROM ranked r
WHERE d.id = r.id AND r.rn > 1;

-- Guarantees at most one live PENDING offer per order even under parallel dispatch workers.
CREATE UNIQUE INDEX IF NOT EXISTS uq_dispatch_offer_pending_order
    ON dispatch_offers (order_id) WHERE status = 'PENDING';
