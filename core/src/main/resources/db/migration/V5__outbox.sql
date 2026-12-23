-- How far the relay has published. Everything after this position is sent again after a crash.
CREATE TABLE outbox_cursor (
  topic text PRIMARY KEY,
  txid  xid8 NOT NULL DEFAULT '0',
  id    bigint NOT NULL DEFAULT 0
);
INSERT INTO outbox_cursor (topic) VALUES ('seat-events');
