package dev.doublebook.edge.proxy;

import java.time.Instant;

/**
 * One state-changing request and the answer to it, as seen from outside the core.
 *
 * @param edge the instance that wrote this. Together with seq it shows a missing record
 * @param session hash of the session token. The token itself is never logged
 */
record Attempt(
    String edge,
    long seq,
    Instant at,
    long micros,
    String method,
    String path,
    String session,
    String key,
    String request,
    int status,
    String answer) {}
