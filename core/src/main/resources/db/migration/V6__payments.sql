-- What is known about the money of a purchase, and when to ask the provider again.
CREATE TABLE payment (
  purchase_id    uuid PRIMARY KEY REFERENCES purchase,
  card           text NOT NULL,
  provider_id    text,
  captured_cents int NOT NULL DEFAULT 0,
  refunded_cents int NOT NULL DEFAULT 0,
  -- Null when nothing is left to do. Whoever works on the payment moves it into the future first.
  next_try_at    timestamptz,
  tries          int NOT NULL DEFAULT 0,
  -- Counts the notices that asked for another look. A worker that has missed one postpones nothing.
  wakes          int NOT NULL DEFAULT 0
);
CREATE INDEX payment_due ON payment (next_try_at) WHERE next_try_at IS NOT NULL;

-- The story of a payment. The key is the name of the step, or the provider's id of a notice, so
-- something that happens again is counted and not written again.
CREATE TABLE payment_step (
  purchase_id uuid NOT NULL REFERENCES purchase,
  key         text NOT NULL,
  what        text NOT NULL,
  cents       int,
  times       int NOT NULL DEFAULT 1,
  -- The number of the request to the provider that this step is about, if it is about one.
  request     int,
  at          timestamptz NOT NULL DEFAULT db_now(),
  PRIMARY KEY (purchase_id, key)
);

-- An event is kept for as long as the money of one of its purchases is on its way.
CREATE INDEX purchase_open_by_event ON purchase (event_id)
 WHERE status IN ('PENDING', 'REFUND_PENDING');

-- For this long a buyer cannot hold a seat again after their hold for it has expired.
ALTER TABLE event ADD COLUMN cool_ttl_s int CHECK (cool_ttl_s >= 0);
UPDATE event SET cool_ttl_s = hold_ttl_s / 2;
ALTER TABLE event ALTER COLUMN cool_ttl_s SET NOT NULL;
