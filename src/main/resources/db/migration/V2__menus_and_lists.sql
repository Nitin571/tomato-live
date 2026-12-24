-- A restaurant with a menu sells only what is on it, at the price stored here. The client's price is ignored.
CREATE TABLE menu_items (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    restaurant_id uuid NOT NULL REFERENCES restaurants(id),
    name          text NOT NULL,
    description   text NOT NULL DEFAULT '',
    price         numeric(8,2) NOT NULL CHECK (price > 0),
    position      int NOT NULL DEFAULT 0,
    UNIQUE (restaurant_id, name)
);
ALTER TABLE restaurants ADD COLUMN cuisine text NOT NULL DEFAULT '';
CREATE INDEX orders_by_restaurant ON orders (restaurant_id, created_at DESC);
CREATE INDEX orders_by_rider ON orders (rider_id, created_at DESC);
