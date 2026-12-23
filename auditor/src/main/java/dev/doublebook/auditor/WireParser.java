package dev.doublebook.auditor;

import dev.doublebook.auditor.WireEntry.Answer;
import dev.doublebook.auditor.WireEntry.Attempt;
import dev.doublebook.auditor.WireEntry.Count;
import dev.doublebook.auditor.WireEntry.Operation;
import dev.doublebook.auditor.WireEntry.Session;
import dev.doublebook.auditor.WireEntry.Told;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;

/**
 * Reads the lines of the log. It shares no code with the edge. docs/spec/wire-log.jsonl has an
 * example of every line, and the tests of both sides read that file.
 */
final class WireParser {

  private static final Pattern HOLDS = Pattern.compile("/api/v1/events/(\\d+)/holds");
  private static final Pattern HOLD = Pattern.compile("/api/v1/holds/([^/]+)");
  private static final Pattern CHECKOUT = Pattern.compile("/api/v1/holds/([^/]+)/checkout");
  private static final String SESSIONS = "/api/v1/sessions";
  private static final Set<String> NOT_ABOUT_SEATS = Set.of(SESSIONS, "/api/v1/arena/events");

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private WireParser() {}

  static WireEntry parse(byte[] line) {
    JsonNode entry = JSON.readTree(line);
    String edge = entry.required("edge").stringValue();
    if (entry.has("count")) {
      return new Count(
          edge,
          entry.required("count").longValue(),
          Instant.parse(entry.required("at").stringValue()),
          entry.required("last").booleanValue());
    }
    String path = entry.required("path").stringValue();
    int status = entry.required("status").intValue();
    return new Attempt(
        edge,
        entry.required("seq").longValue(),
        !NOT_ABOUT_SEATS.contains(path),
        status,
        status >= 200 && status < 300 ? told(entry, path) : null);
  }

  private static Told told(JsonNode entry, String path) {
    JsonNode answer = read(entry.path("answer"));
    if (path.equals(SESSIONS)) {
      UUID buyer = uuid(answer.path("buyerId"));
      return buyer == null
          ? null
          : new Session(
              entry.path("session").stringValue(null),
              buyer,
              Instant.parse(answer.path("expiresAt").stringValue()));
    }
    boolean delete = entry.path("method").stringValue("").equals("DELETE");
    Matcher holds = HOLDS.matcher(path);
    if (!delete && holds.matches()) {
      return hold(entry, Long.parseLong(holds.group(1)), answer);
    }
    Matcher checkout = CHECKOUT.matcher(path);
    if (!delete && checkout.matches()) {
      return checkout(entry, UUID.fromString(checkout.group(1)), answer);
    }
    Matcher release = HOLD.matcher(path);
    if (delete && release.matches()) {
      UUID hold = UUID.fromString(release.group(1));
      return answer(entry, Operation.RELEASE, null, hold, null, null, null, null);
    }
    return null;
  }

  private static Answer hold(JsonNode entry, long event, JsonNode answer) {
    List<Integer> asked = seats(read(entry.path("request")).path("seats"));
    List<Integer> given = seats(answer.path("seats"));
    UUID hold = uuid(answer.path("holdId"));
    if (asked.isEmpty()) {
      // The core has read a request that the auditor cannot read. That is no evidence against it.
      return null;
    }
    String misfit = null;
    if (hold == null || given.isEmpty()) {
      misfit = "names no hold";
    } else if (answer.path("eventId").longValue(-1) != event) {
      misfit = "names another event";
    } else if (!given.equals(asked)) {
      misfit = "names other seats";
    }
    return answer(
        entry, Operation.HOLD, event, hold, null, given.isEmpty() ? asked : given, null, misfit);
  }

  private static Answer checkout(JsonNode entry, UUID hold, JsonNode answer) {
    record Ticket(long event, int seat, UUID id) {}
    List<Ticket> tickets =
        answer
            .path("tickets")
            .valueStream()
            .map(t ->
                new Ticket(
                    t.path("eventId").longValue(0),
                    t.path("seatNo").intValue(0),
                    uuid(t.path("ticketId"))))
            .toList();
    UUID purchase = uuid(answer.path("purchaseId"));
    boolean complete =
        tickets.stream().allMatch(t -> t.event() > 0 && t.seat() > 0 && t.id() != null);
    if (purchase == null || tickets.isEmpty() || !complete) {
      return answer(entry, Operation.CHECKOUT, null, hold, purchase, null, null, "names no ticket");
    }
    String misfit = null;
    if (!hold.equals(uuid(answer.path("holdId")))) {
      misfit = "names another hold";
    } else if (tickets.stream().map(Ticket::event).distinct().count() > 1) {
      misfit = "names tickets for 2 events";
    }
    return answer(
        entry,
        Operation.CHECKOUT,
        tickets.getFirst().event(),
        hold,
        purchase,
        tickets.stream().map(Ticket::seat).toList(),
        tickets.stream().map(Ticket::id).toList(),
        misfit);
  }

  private static Answer answer(
      JsonNode entry,
      Operation operation,
      Long event,
      UUID hold,
      UUID purchase,
      List<Integer> seats,
      List<UUID> tickets,
      String misfit) {
    return new Answer(
        entry.path("edge").stringValue(),
        entry.path("seq").longValue(),
        Instant.parse(entry.path("at").stringValue()),
        operation,
        entry.path("session").stringValue(null),
        // The core ignores this header on a release, so it promises nothing there.
        operation == Operation.RELEASE ? null : entry.path("key").stringValue(null),
        event,
        hold,
        purchase,
        seats,
        tickets,
        misfit);
  }

  /** From bytes, as the core reads them. A byte order mark is legal there and not in a string. */
  private static JsonNode read(JsonNode text) {
    try {
      return JSON.readTree(text.stringValue("").getBytes(StandardCharsets.UTF_8));
    } catch (JacksonException e) {
      return MissingNode.getInstance();
    }
  }

  /** Sorted and without repetition, because a request may name a seat twice and in any order. */
  private static List<Integer> seats(JsonNode seats) {
    return seats
        .valueStream()
        .flatMapToInt(seat -> seat.intValueOpt().stream())
        .distinct()
        .sorted()
        .boxed()
        .toList();
  }

  private static UUID uuid(JsonNode node) {
    try {
      return UUID.fromString(node.stringValue(""));
    } catch (IllegalArgumentException e) {
      return null;
    }
  }
}
