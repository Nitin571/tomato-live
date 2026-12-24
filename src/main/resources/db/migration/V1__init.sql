CREATE TABLE users (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    role          text NOT NULL CHECK (role IN ('CUSTOMER','RESTAURANT','RIDER','ADMIN')),
    name          text NOT NULL,
    email         text UNIQUE,
    password_hash text,
    created_at    timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE customers (
    id  uuid PRIMARY KEY REFERENCES users(id),
    lat double precision,           -- saved address, used when an order gives no drop point
    lng double precision
);

CREATE TABLE restaurants (
    id   uuid PRIMARY KEY REFERENCES users(id),
    name text NOT NULL,
    lat  double precision NOT NULL,
    lng  double precision NOT NULL
);

-- active_load   = orders the rider has accepted and not yet delivered
-- reserved_load = open offers waiting for this rider's answer
-- The CHECK is the last line of defence: Postgres itself refuses to overload a rider.
CREATE TABLE riders (
    id            uuid PRIMARY KEY REFERENCES users(id),
    capacity      int NOT NULL CHECK (capacity BETWEEN 1 AND 10),
    active_load   int NOT NULL DEFAULT 0 CHECK (active_load >= 0),
    reserved_load int NOT NULL DEFAULT 0 CHECK (reserved_load >= 0),
    CONSTRAINT rider_never_over_capacity CHECK (active_load + reserved_load <= capacity)
);

CREATE TABLE orders (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    customer_id     uuid NOT NULL REFERENCES customers(id),
    restaurant_id   uuid NOT NULL REFERENCES restaurants(id),
    rider_id        uuid REFERENCES riders(id),
    status          text NOT NULL DEFAULT 'PLACED'
                    CHECK (status IN ('PLACED','ACCEPTED','READY','PICKED_UP','DELIVERED','CANCELLED')),
    payment_status  text NOT NULL DEFAULT 'PENDING'
                    CHECK (payment_status IN ('PENDING','PAID','REFUND_PENDING')),
    items           jsonb NOT NULL,
    total           numeric(12,2) NOT NULL CHECK (total > 0),
    drop_lat        double precision NOT NULL,
    drop_lng        double precision NOT NULL,
    idempotency_key text NOT NULL,
    request_hash    text NOT NULL,
    cancel_reason   text,
    created_at      timestamptz NOT NULL DEFAULT now(),
    promised_at     timestamptz NOT NULL,
    paid_at         timestamptz,
    accepted_at     timestamptz,
    ready_at        timestamptz,
    assigned_at     timestamptz,
    picked_up_at    timestamptz,
    delivered_at    timestamptz,
    cancelled_at    timestamptz,
    CONSTRAINT one_order_per_idempotency_key UNIQUE (customer_id, idempotency_key),
    CONSTRAINT accepted_only_when_paid CHECK (status IN ('PLACED','CANCELLED') OR payment_status = 'PAID'),
    CONSTRAINT picked_up_needs_rider CHECK (status NOT IN ('PICKED_UP','DELIVERED') OR rider_id IS NOT NULL)
);
CREATE INDEX orders_by_customer ON orders (customer_id, created_at DESC);
CREATE INDEX orders_by_rider_active ON orders (rider_id) WHERE status IN ('READY','PICKED_UP');
CREATE INDEX orders_open ON orders (promised_at) WHERE status NOT IN ('DELIVERED','CANCELLED');

CREATE TABLE offers (
    id         uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id   uuid NOT NULL REFERENCES orders(id),
    rider_id   uuid NOT NULL REFERENCES riders(id),
    status     text NOT NULL DEFAULT 'PENDING'
               CHECK (status IN ('PENDING','ACCEPTED','EXPIRED','REJECTED','CANCELLED')),
    round      int NOT NULL DEFAULT 1,
    distance_m double precision NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL,
    decided_at timestamptz
);
-- An order can never have two live offers, and can never be accepted twice.
CREATE UNIQUE INDEX one_live_offer_per_order     ON offers (order_id) WHERE status = 'PENDING';
CREATE UNIQUE INDEX one_accepted_offer_per_order ON offers (order_id) WHERE status = 'ACCEPTED';
CREATE INDEX offers_pending_by_rider ON offers (rider_id) WHERE status = 'PENDING';
CREATE INDEX offers_by_order ON offers (order_id);

-- The dispatch queue. One row per READY order that still needs a rider.
-- run_at in the future = a delayed job (offer timeout or retry).
CREATE TABLE dispatch_jobs (
    order_id    uuid PRIMARY KEY REFERENCES orders(id),
    run_at      timestamptz NOT NULL DEFAULT now(),
    enqueued_at timestamptz NOT NULL DEFAULT now(),
    round       int NOT NULL DEFAULT 1,
    misses      int NOT NULL DEFAULT 0
);
CREATE INDEX dispatch_jobs_due ON dispatch_jobs (run_at);

CREATE TABLE payment_events (
    id           text PRIMARY KEY,       -- provider's event id: makes the webhook idempotent
    type         text NOT NULL,
    order_id     uuid REFERENCES orders(id),
    amount       numeric(12,2),
    payload_hash text NOT NULL,
    received_at  timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE order_events (
    id       bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    order_id uuid NOT NULL REFERENCES orders(id),
    type     text NOT NULL,
    actor_id uuid,
    detail   text,
    at       timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX order_events_by_order ON order_events (order_id, id);
