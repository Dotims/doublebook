package dev.doublebook.edge.proxy;

import java.time.Instant;

/**
 * One state-changing request and the answer to it, as seen from outside the core.
 *
 * @param edge the instance that wrote this
 * @param seq counts the attempts of this instance from 1, so a missing record can be noticed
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
