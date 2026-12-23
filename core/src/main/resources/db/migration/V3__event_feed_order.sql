-- The auditor reads events in this order, a page at a time.
CREATE INDEX domain_event_by_txid_id ON domain_event (txid, id);
DROP INDEX domain_event_by_txid;
