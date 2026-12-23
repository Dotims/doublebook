-- Every hold needs this number. Counting the seats each time cost more the bigger the venue was.
ALTER TABLE event ADD COLUMN seat_count int CHECK (seat_count > 0);
UPDATE event e SET seat_count = (SELECT count(*) FROM seat s WHERE s.event_id = e.id);
ALTER TABLE event ALTER COLUMN seat_count SET NOT NULL;
