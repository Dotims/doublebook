-- What visitors were told, from the log of the edges. The same answer to the same request is
-- stored once, however often it was repeated.
CREATE TABLE wire_answer (
  id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  edge        text NOT NULL,
  seq         bigint NOT NULL,
  at          timestamptz NOT NULL,
  operation   text NOT NULL CHECK (operation IN ('HOLD', 'CHECKOUT', 'RELEASE')),
  session     text,
  key         text,
  event_id    bigint NOT NULL,
  hold_id     uuid,
  purchase_id uuid,
  seats       int[],
  tickets     uuid[],
  misfit      text,
  UNIQUE NULLS NOT DISTINCT
    (session, key, operation, event_id, hold_id, purchase_id, seats, tickets, misfit)
);
CREATE INDEX wire_answer_by_event ON wire_answer (event_id);

CREATE TABLE wire_session (
  session    text PRIMARY KEY,
  buyer_id   uuid NOT NULL,
  expires_at timestamptz NOT NULL
);
CREATE INDEX wire_session_by_expiry ON wire_session (expires_at);

-- What the auditor knows about the log of each edge. Nothing but the auditor reads the state.
CREATE TABLE wire_edge (
  edge  text PRIMARY KEY,
  state jsonb NOT NULL
);

-- broken_at is set when the broker itself has lost lines, so that nobody can count them.
CREATE TABLE wire_position (
  topic_id    text NOT NULL,
  partition   int NOT NULL,
  next_offset bigint NOT NULL DEFAULT 0,
  broken_at   timestamptz,
  PRIMARY KEY (topic_id, partition)
);
