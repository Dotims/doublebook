-- How far the payment provider's own record has been read, and what was in it. There is 1 row.
CREATE TABLE provider_ledger (
  ledger         text PRIMARY KEY,
  read_to        bigint NOT NULL DEFAULT 0,
  -- When the provider was last seen to have lost entries. Older purchases may be missing there.
  lost_at        timestamptz,
  payments       bigint NOT NULL DEFAULT 0,
  captured_cents bigint NOT NULL DEFAULT 0,
  refunded_cents bigint NOT NULL DEFAULT 0,
  unchecked      bigint NOT NULL DEFAULT 0
);

CREATE TABLE provider_payment (
  id             text PRIMARY KEY,
  -- Null if the provider was given a reference that is no purchase.
  purchase_id    uuid,
  event_id       bigint NOT NULL,
  currency       text NOT NULL,
  captured_cents bigint NOT NULL,
  refunded_cents bigint NOT NULL,
  -- When the auditor read that money was taken, by the clock of the database.
  captured_at    timestamptz,
  -- True once the money and the tickets have been seen to agree.
  settled        boolean NOT NULL DEFAULT false,
  entries        jsonb NOT NULL
);
CREATE INDEX provider_payment_by_purchase ON provider_payment (purchase_id);
CREATE INDEX provider_payment_by_event ON provider_payment (event_id);
CREATE INDEX provider_payment_unsettled ON provider_payment (id) WHERE NOT settled;

-- Tickets that take longer than the checkout are shown when the visitor looks at the purchase.
ALTER TABLE wire_answer DROP CONSTRAINT wire_answer_operation_check;
ALTER TABLE wire_answer ADD CONSTRAINT wire_answer_operation_check
  CHECK (operation IN ('HOLD', 'CHECKOUT', 'LOOK', 'RELEASE'));
