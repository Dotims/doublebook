package dev.doublebook.core.identity;

import java.util.UUID;

/** The authenticated caller. A handler that declares this parameter requires a valid token. */
public record Buyer(UUID id) {}
