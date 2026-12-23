-- One seat can break the same rule twice, so check and subject do not identify a violation.
ALTER TABLE violation DROP CONSTRAINT violation_check_id_subject_key;

-- Set for a violation caused by one event. Null for a condition, which lasts until ended_at.
ALTER TABLE violation ADD COLUMN domain_event_id bigint;
ALTER TABLE violation ADD COLUMN ended_at timestamptz;
UPDATE violation
   SET domain_event_id = CAST(details->>'domainEventId' AS bigint)
 WHERE check_id LIKE 'history/%' AND check_id <> 'history/missing-event';

CREATE UNIQUE INDEX violation_one_per_event ON violation (check_id, domain_event_id);
CREATE UNIQUE INDEX violation_one_open_condition ON violation (check_id, subject)
 WHERE domain_event_id IS NULL AND ended_at IS NULL;
