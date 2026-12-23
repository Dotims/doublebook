package dev.doublebook.payments;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Locale;

/** A test card. Each one makes the provider behave in its own way. */
public enum Card {
  /** Takes the money at once and says so once. */
  OK,
  DECLINED,
  /** Takes the money after 2 seconds. */
  SLOW,
  /** Sends every notice 5 times at the same moment. */
  REPEATS,
  /** Sends the notices in the wrong order, the last one about an earlier attempt that failed. */
  REORDERS,
  /** Takes the money after 2 seconds and never sends a notice. */
  SILENT,
  /** Takes only half of what it was asked for. */
  UNDERPAYS,
  /** Takes the money and never answers the first request for it. */
  HANGS,
  /** Takes the money or gives it back, and answers the first request for it with an error. */
  ERRORS,
  /** Takes the money only after the buyer's time is up. Nobody can cancel that. */
  LATE;

  @JsonValue
  public String label() {
    return name().toLowerCase(Locale.ROOT);
  }

  @JsonCreator
  public static Card of(String label) {
    return valueOf(label.toUpperCase(Locale.ROOT));
  }
}
