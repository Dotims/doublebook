package dev.doublebook.edge.proxy;

import java.time.Instant;

/**
 * How many attempts one edge has recorded up to a moment. It tells the auditor which records are
 * missing, also at the end of a series, and that a quiet log is quiet because nobody asks.
 *
 * @param last the edge has stopped and records nothing more
 */
record Count(String edge, long count, Instant at, boolean last) {}
