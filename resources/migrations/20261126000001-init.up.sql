CREATE EXTENSION IF NOT EXISTS pg_trgm;
--;;
CREATE TABLE products (
  id          BIGSERIAL PRIMARY KEY,
  sku         TEXT NOT NULL UNIQUE,
  name        TEXT NOT NULL CHECK (length(btrim(name)) > 0),
  description TEXT NOT NULL DEFAULT '',
  category    TEXT NOT NULL,
  price       NUMERIC(12,2) NOT NULL CHECK (price >= 0),
  stock       INTEGER NOT NULL CHECK (stock >= 0),
  weight_kg   NUMERIC(10,3) NOT NULL CHECK (weight_kg >= 0),
  version     INTEGER NOT NULL DEFAULT 1,
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  deleted_at  TIMESTAMPTZ
);
--;;
CREATE INDEX products_active_category_idx ON products (category) WHERE deleted_at IS NULL;
--;;
CREATE INDEX products_name_trgm_idx ON products USING gin (name gin_trgm_ops);
--;;
CREATE INDEX products_sku_trgm_idx ON products USING gin (sku gin_trgm_ops);
--;;
CREATE INDEX products_description_trgm_idx ON products USING gin (description gin_trgm_ops);
--;;
CREATE TABLE orders (
  id              UUID PRIMARY KEY,
  idempotency_key TEXT UNIQUE,
  request_hash    TEXT,
  status          TEXT NOT NULL,
  customer_name   TEXT NOT NULL,
  customer_email  TEXT NOT NULL,
  total           NUMERIC(12,2) NOT NULL CHECK (total >= 0),
  payment_ref     TEXT NOT NULL,
  card_last4      TEXT NOT NULL,
  created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);
--;;
CREATE INDEX orders_created_at_idx ON orders (created_at DESC);
--;;
CREATE TABLE order_items (
  id         BIGSERIAL PRIMARY KEY,
  order_id   UUID NOT NULL REFERENCES orders (id),
  product_id BIGINT NOT NULL REFERENCES products (id),
  sku        TEXT NOT NULL,
  name       TEXT NOT NULL,
  unit_price NUMERIC(12,2) NOT NULL,
  quantity   INTEGER NOT NULL CHECK (quantity > 0),
  line_total NUMERIC(12,2) NOT NULL
);
--;;
CREATE INDEX order_items_order_id_idx ON order_items (order_id);
