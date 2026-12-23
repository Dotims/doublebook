-- The only clock the sale path reads.
CREATE FUNCTION db_now() RETURNS timestamptz
  LANGUAGE sql VOLATILE
  RETURN clock_timestamp();

CREATE TABLE event (
  id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  name       text NOT NULL,
  hold_ttl_s int NOT NULL CHECK (hold_ttl_s > 0),
  pay_ttl_s  int NOT NULL CHECK (pay_ttl_s >= 0),
  max_ttl_s  int NOT NULL CHECK (max_ttl_s >= hold_ttl_s),
  created_at timestamptz NOT NULL DEFAULT db_now()
);

CREATE TABLE seat (
  event_id    bigint NOT NULL REFERENCES event,
  seat_no     int NOT NULL,
  section     text NOT NULL,
  row_no      int NOT NULL,
  col_no      int NOT NULL,
  price_cents int NOT NULL CHECK (price_cents > 0),
  status      text NOT NULL DEFAULT 'FREE',
  hold_id     uuid,
  held_until  timestamptz,
  ticket_id   uuid,
  version     bigint NOT NULL DEFAULT 0,
  PRIMARY KEY (event_id, seat_no),
  CONSTRAINT seat_state_shape CHECK (
       (status = 'FREE' AND hold_id IS NULL AND held_until IS NULL AND ticket_id IS NULL)
    OR (status = 'HELD' AND hold_id IS NOT NULL AND held_until IS NOT NULL AND ticket_id IS NULL)
    OR (status = 'SOLD' AND hold_id IS NULL AND held_until IS NULL AND ticket_id IS NOT NULL))
);
CREATE INDEX seat_by_hold ON seat (hold_id) WHERE hold_id IS NOT NULL;

CREATE TABLE buyer (
  id         uuid PRIMARY KEY,
  pseudonym  text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT db_now()
);

CREATE TABLE hold (
  id         uuid PRIMARY KEY,
  event_id   bigint NOT NULL REFERENCES event,
  buyer_id   uuid NOT NULL REFERENCES buyer,
  seat_nos   int[] NOT NULL,
  status     text NOT NULL CHECK (status IN ('ACTIVE', 'CONVERTED', 'RELEASED', 'EXPIRED')),
  created_at timestamptz NOT NULL,
  expires_at timestamptz NOT NULL,
  extended   boolean NOT NULL DEFAULT false,
  ended_at   timestamptz
);
CREATE UNIQUE INDEX hold_one_live_per_buyer ON hold (event_id, buyer_id) WHERE status = 'ACTIVE';
CREATE INDEX hold_expiry ON hold (expires_at) WHERE status = 'ACTIVE';

CREATE TABLE purchase (
  id           uuid PRIMARY KEY,
  hold_id      uuid NOT NULL UNIQUE REFERENCES hold,
  buyer_id     uuid NOT NULL REFERENCES buyer,
  event_id     bigint NOT NULL REFERENCES event,
  amount_cents int NOT NULL,
  status       text NOT NULL CHECK (status IN ('PENDING', 'PAID', 'FAILED', 'REFUND_PENDING', 'REFUNDED')),
  created_at   timestamptz NOT NULL DEFAULT db_now(),
  settled_at   timestamptz
);

CREATE TABLE ticket (
  id          uuid PRIMARY KEY,
  event_id    bigint NOT NULL,
  seat_no     int NOT NULL,
  buyer_id    uuid NOT NULL REFERENCES buyer,
  purchase_id uuid NOT NULL REFERENCES purchase,
  status      text NOT NULL CHECK (status IN ('VALID', 'VOID')),
  issued_at   timestamptz NOT NULL,
  FOREIGN KEY (event_id, seat_no) REFERENCES seat
);
-- Backstop for I1: even wrong application code cannot store 2 valid tickets for a seat.
CREATE UNIQUE INDEX ticket_one_valid_per_seat ON ticket (event_id, seat_no) WHERE status = 'VALID';
CREATE INDEX ticket_by_buyer ON ticket (buyer_id);

CREATE TABLE idempotency (
  buyer_id     uuid NOT NULL,
  key          text NOT NULL,
  operation    text NOT NULL,
  request_hash text NOT NULL,
  resource_id  uuid,
  created_at   timestamptz NOT NULL DEFAULT db_now(),
  PRIMARY KEY (buyer_id, key)
);

CREATE TABLE domain_event (
  id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  txid         xid8 NOT NULL DEFAULT pg_current_xact_id(),
  type         text NOT NULL,
  event_id     bigint NOT NULL,
  seat_no      int NOT NULL,
  seat_version bigint NOT NULL,
  hold_id      uuid,
  ticket_id    uuid,
  purchase_id  uuid,
  buyer_id     uuid,
  occurred_at  timestamptz NOT NULL DEFAULT db_now(),
  data         jsonb NOT NULL DEFAULT '{}'
);
CREATE INDEX domain_event_by_txid ON domain_event (txid);
