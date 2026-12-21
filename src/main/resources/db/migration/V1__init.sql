CREATE TABLE users (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  role TEXT NOT NULL CHECK (role IN ('CUSTOMER','RESTAURANT','RIDER','ADMIN')),
  email TEXT UNIQUE,
  password_hash TEXT,
  lat DOUBLE PRECISION,
  lng DOUBLE PRECISION
);
CREATE TABLE riders (
  user_id UUID PRIMARY KEY REFERENCES users(id),
  capacity INT NOT NULL CHECK (capacity > 0),
  active_orders INT NOT NULL DEFAULT 0,
  CHECK (active_orders BETWEEN 0 AND capacity)
);
CREATE TABLE orders (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  customer_id UUID NOT NULL REFERENCES users(id),
  restaurant_id UUID NOT NULL REFERENCES users(id),
  rider_id UUID REFERENCES riders(user_id),
  status TEXT NOT NULL DEFAULT 'PLACED'
    CHECK (status IN ('PLACED','ACCEPTED','READY','PICKED_UP','DELIVERED','CANCELLED')),
  payment_status TEXT NOT NULL DEFAULT 'PENDING' CHECK (payment_status IN ('PENDING','PAID')),
  total NUMERIC(10,2) NOT NULL CHECK (total > 0),
  drop_lat DOUBLE PRECISION NOT NULL,
  drop_lng DOUBLE PRECISION NOT NULL,
  ready_at TIMESTAMPTZ,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE offers (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  order_id UUID NOT NULL REFERENCES orders(id),
  rider_id UUID NOT NULL REFERENCES riders(user_id),
  status TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','ACCEPTED','EXPIRED')),
  expires_at TIMESTAMPTZ NOT NULL
);
CREATE UNIQUE INDEX one_pending_offer_per_order ON offers(order_id) WHERE status = 'PENDING';
CREATE INDEX offers_by_rider ON offers(rider_id, status);
CREATE TABLE idempotency_keys (
  customer_id UUID NOT NULL REFERENCES users(id),
  idem_key TEXT NOT NULL,
  request_hash TEXT NOT NULL,
  order_id UUID NOT NULL REFERENCES orders(id),
  PRIMARY KEY (customer_id, idem_key)
);
CREATE TABLE webhook_events (
  event_id TEXT PRIMARY KEY,
  received_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE dispatch_jobs (
  order_id UUID PRIMARY KEY REFERENCES orders(id),
  next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX dispatch_jobs_due ON dispatch_jobs(next_attempt_at);
