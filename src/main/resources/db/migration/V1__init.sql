CREATE TABLE users (
    id          UUID PRIMARY KEY,
    role        TEXT NOT NULL CHECK (role IN ('CUSTOMER', 'RESTAURANT', 'RIDER', 'ADMIN')),
    name        TEXT NOT NULL,
    email       TEXT UNIQUE,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE restaurants (
    id          UUID PRIMARY KEY REFERENCES users(id),
    name        TEXT NOT NULL,
    lat         DOUBLE PRECISION NOT NULL,
    lng         DOUBLE PRECISION NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE riders (
    id                  UUID PRIMARY KEY REFERENCES users(id),
    capacity            INT NOT NULL CHECK (capacity > 0),
    active_orders_count INT NOT NULL DEFAULT 0,
    last_lat            DOUBLE PRECISION,
    last_lng            DOUBLE PRECISION,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_rider_capacity CHECK (active_orders_count >= 0 AND active_orders_count <= capacity)
);

CREATE TABLE customers (
    id          UUID PRIMARY KEY REFERENCES users(id),
    default_lat DOUBLE PRECISION NOT NULL,
    default_lng DOUBLE PRECISION NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE orders (
    id                UUID PRIMARY KEY,
    customer_id       UUID NOT NULL REFERENCES customers(id),
    restaurant_id     UUID NOT NULL REFERENCES restaurants(id),
    assigned_rider_id UUID REFERENCES riders(id),
    status            TEXT NOT NULL CHECK (status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED')),
    payment_status    TEXT NOT NULL DEFAULT 'PENDING' CHECK (payment_status IN ('PENDING', 'PAID', 'FAILED')),
    total             NUMERIC(10, 2) NOT NULL CHECK (total >= 0),
    items             JSONB NOT NULL,
    pickup_lat        DOUBLE PRECISION NOT NULL,
    pickup_lng        DOUBLE PRECISION NOT NULL,
    dropoff_lat       DOUBLE PRECISION NOT NULL,
    dropoff_lng       DOUBLE PRECISION NOT NULL,
    paid_at           TIMESTAMPTZ,
    assigned_at       TIMESTAMPTZ,
    ready_at          TIMESTAMPTZ,
    picked_up_at      TIMESTAMPTZ,
    delivered_at      TIMESTAMPTZ,
    cancelled_at      TIMESTAMPTZ,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_orders_customer   ON orders(customer_id);
CREATE INDEX idx_orders_restaurant ON orders(restaurant_id);
CREATE INDEX idx_orders_rider      ON orders(assigned_rider_id) WHERE assigned_rider_id IS NOT NULL;
CREATE INDEX idx_orders_ready_unassigned ON orders(status, ready_at)
    WHERE status = 'READY' AND assigned_rider_id IS NULL;

CREATE TABLE idempotency_keys (
    user_id         UUID NOT NULL REFERENCES users(id),
    idempotency_key TEXT NOT NULL,
    request_hash    TEXT NOT NULL,
    order_id        UUID NOT NULL REFERENCES orders(id),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, idempotency_key)
);

CREATE TABLE offers (
    id           UUID PRIMARY KEY,
    order_id     UUID NOT NULL REFERENCES orders(id),
    rider_id     UUID NOT NULL REFERENCES riders(id),
    status       TEXT NOT NULL CHECK (status IN ('PENDING', 'ACCEPTED', 'EXPIRED', 'CANCELLED')),
    expires_at   TIMESTAMPTZ NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    responded_at TIMESTAMPTZ
);

-- Prevents more than one active (PENDING or ACCEPTED) offer per order at the DB level.
-- Deliberately omits UNIQUE(order_id, rider_id) so riders can be re-tried after cooldown.
CREATE UNIQUE INDEX uq_offers_active_order ON offers(order_id)
    WHERE status IN ('PENDING', 'ACCEPTED');
CREATE INDEX idx_offers_rider_pending  ON offers(rider_id, expires_at) WHERE status = 'PENDING';
CREATE INDEX idx_offers_pending_expiry ON offers(expires_at) WHERE status = 'PENDING';

CREATE TABLE webhook_events (
    event_id    TEXT PRIMARY KEY,
    event_type  TEXT NOT NULL,
    order_id    UUID,
    received_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE order_events (
    id         BIGSERIAL PRIMARY KEY,
    order_id   UUID NOT NULL REFERENCES orders(id),
    event_type TEXT NOT NULL,
    actor_id   UUID,
    actor_role TEXT,
    metadata   JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_order_events_order ON order_events(order_id, created_at);
