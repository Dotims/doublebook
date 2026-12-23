-- A closed event takes no new holds. Once its last hold must have ended, it is deleted as a whole.
ALTER TABLE event
  ADD COLUMN closes_at timestamptz,
  ADD COLUMN arena boolean NOT NULL DEFAULT false;
UPDATE event SET closes_at = created_at + interval '1 day', arena = (name = 'Arena');
ALTER TABLE event ALTER COLUMN closes_at SET NOT NULL;

-- Without these, every deleted row would scan the tables that refer to it.
CREATE INDEX ticket_by_seat ON ticket (event_id, seat_no);
CREATE INDEX ticket_by_purchase ON ticket (purchase_id);
CREATE INDEX purchase_by_buyer ON purchase (buyer_id);
CREATE INDEX hold_by_buyer ON hold (buyer_id);
