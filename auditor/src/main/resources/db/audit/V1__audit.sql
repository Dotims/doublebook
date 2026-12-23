CREATE TABLE violation (
  id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  invariant   text NOT NULL,
  check_id    text NOT NULL,
  subject     text NOT NULL,
  message     text NOT NULL,
  detected_at timestamptz NOT NULL DEFAULT clock_timestamp(),
  details     jsonb NOT NULL,
  evidence    jsonb NOT NULL,
  draft_path  text,
  UNIQUE (check_id, subject)
);
