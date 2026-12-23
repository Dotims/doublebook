package dev.doublebook.auditor;

import com.fasterxml.jackson.annotation.JsonRawValue;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Keeps every violation with a copy of the facts taken at the moment of detection. */
public final class ViolationStore {

  public record Violation(
      long id,
      String invariant,
      String checkId,
      String subject,
      String message,
      OffsetDateTime detectedAt,
      OffsetDateTime endedAt,
      @JsonRawValue String details,
      @JsonRawValue String evidence,
      String draftPath) {}

  private static final String SELECT =
      """
      SELECT id, invariant, check_id, subject, message, detected_at, ended_at,
             details::text AS details, evidence::text AS evidence, draft_path
        FROM audit.violation
      """;

  private final JdbcClient jdbc;
  private final Path draftsDir;

  ViolationStore(JdbcClient jdbc, Path draftsDir) {
    this.jdbc = jdbc;
    this.draftsDir = draftsDir;
  }

  /** An event that broke a rule. False if it is on record, for example from before a restart. */
  boolean record(Finding brokenByEvent) {
    boolean known =
        jdbc.sql(
                """
                SELECT EXISTS (SELECT 1 FROM audit.violation
                                WHERE check_id = :check AND domain_event_id = :event)
                """)
            .param("check", brokenByEvent.checkId())
            .param("event", brokenByEvent.domainEventId())
            .query(Boolean.class)
            .single();
    if (!known) {
      insert(brokenByEvent);
    }
    return !known;
  }

  /** Whether this condition is on record and has not ended. */
  boolean isOpen(Finding condition) {
    return jdbc.sql(
            """
            SELECT EXISTS (SELECT 1 FROM audit.violation
                            WHERE check_id = :check AND subject = :subject
                              AND domain_event_id IS NULL AND ended_at IS NULL)
            """)
        .param("check", condition.checkId())
        .param("subject", condition.subject())
        .query(Boolean.class)
        .single();
  }

  /**
   * Takes the conditions that are violated right now. Opens a violation for each new one, ends the
   * ones that are gone, and returns the new ones.
   */
  List<Finding> update(List<Finding> conditions) {
    record Open(long id, String checkId, String subject) {}
    Map<List<String>, Long> open = new HashMap<>();
    jdbc.sql(
            """
            SELECT id, check_id, subject FROM audit.violation
             WHERE domain_event_id IS NULL AND ended_at IS NULL
            """)
        .query(Open.class)
        .list()
        .forEach(v -> open.put(List.of(v.checkId(), v.subject()), v.id()));
    Set<List<String>> seen = new HashSet<>();
    List<Finding> fresh = new ArrayList<>();
    for (Finding condition : conditions) {
      List<String> key = List.of(condition.checkId(), condition.subject());
      if (seen.add(key) && open.remove(key) == null) {
        insert(condition);
        fresh.add(condition);
      }
    }
    for (long gone : open.values()) {
      jdbc.sql("UPDATE audit.violation SET ended_at = clock_timestamp() WHERE id = :id")
          .param("id", gone)
          .update();
    }
    return fresh;
  }

  /** A report draft for every violation that has none yet, also after a crash in between. */
  void writeDrafts() {
    jdbc.sql(SELECT + " WHERE draft_path IS NULL ORDER BY id")
        .query(Violation.class)
        .list()
        .forEach(this::writeDraft);
  }

  private void insert(Finding finding) {
    jdbc.sql(
            """
            INSERT INTO audit.violation (invariant, check_id, subject, domain_event_id, message,
                                   details, evidence)
            VALUES (:invariant, :checkId, :subject, :domainEventId, :message,
                    CAST(:details AS jsonb), CAST(:evidence AS jsonb))
            """)
        .param("invariant", finding.invariant())
        .param("checkId", finding.checkId())
        .param("subject", finding.subject())
        .param("domainEventId", finding.domainEventId(), Types.BIGINT)
        .param("message", finding.message())
        .param("details", finding.detailsJson())
        .param("evidence", freeze(finding))
        .update();
  }

  List<Violation> all() {
    return jdbc.sql(SELECT + " ORDER BY id").query(Violation.class).list();
  }

  int count() {
    return jdbc.sql("SELECT count(*) FROM audit.violation").query(Integer.class).single();
  }

  /** The rows are copied, so later cleanup in the core cannot remove the evidence. */
  private String freeze(Finding finding) {
    if (finding.eventId() == null || finding.seatNo() == null) {
      return "{}";
    }
    return jdbc.sql(
            """
            SELECT jsonb_build_object(
                     'frozenAt', db_now(),
                     'seat', (SELECT to_jsonb(s) FROM seat s
                               WHERE s.event_id = :e AND s.seat_no = :n),
                     'tickets', (SELECT coalesce(jsonb_agg(to_jsonb(t) ORDER BY t.issued_at), '[]')
                                   FROM ticket t WHERE t.event_id = :e AND t.seat_no = :n),
                     'holds', (SELECT coalesce(jsonb_agg(to_jsonb(h) ORDER BY h.created_at), '[]')
                                 FROM hold h WHERE h.event_id = :e AND :n = ANY (h.seat_nos)),
                     'purchases', (SELECT coalesce(jsonb_agg(to_jsonb(u) ORDER BY u.created_at), '[]')
                                     FROM purchase u JOIN hold h ON h.id = u.hold_id
                                    WHERE h.event_id = :e AND :n = ANY (h.seat_nos)),
                     'payments', (SELECT coalesce(jsonb_agg(to_jsonb(p) ORDER BY p.id), '[]')
                                    FROM audit.provider_payment p
                                    JOIN purchase u ON u.id = p.purchase_id
                                    JOIN hold h ON h.id = u.hold_id
                                   WHERE h.event_id = :e AND :n = ANY (h.seat_nos)),
                     'events', (SELECT coalesce(jsonb_agg(to_jsonb(d) ORDER BY d.id), '[]')
                                  FROM (SELECT * FROM domain_event
                                         WHERE event_id = :e AND seat_no = :n
                                         ORDER BY id DESC LIMIT 50) d),
                     'answers', (SELECT coalesce(jsonb_agg(to_jsonb(a) - 'key' ORDER BY a.id), '[]')
                                   FROM (SELECT * FROM audit.wire_answer
                                          WHERE event_id = :e AND :n = ANY (seats)
                                          ORDER BY id DESC LIMIT 50) a))::text
            """)
        .param("e", finding.eventId())
        .param("n", finding.seatNo())
        .query(String.class)
        .single();
  }

  private void writeDraft(Violation violation) {
    String name = "incident-draft-%04d-%s.md".formatted(violation.id(), violation.invariant());
    String body =
        """
        # Incident draft %d: %s violated

        Status: draft written by the auditor. Nobody has reviewed it yet.

        ## What the auditor saw

        - Invariant: %s
        - Check: `%s`
        - Subject: %s
        - Finding: %s

        ## Details

        ```json
        %s
        ```

        ## Frozen evidence

        ```json
        %s
        ```

        ## To be written by a person

        - Cause
        - Fix
        - Regression test
        """
            .formatted(
                violation.id(),
                violation.invariant(),
                violation.invariant(),
                violation.checkId(),
                violation.subject(),
                violation.message(),
                violation.details(),
                violation.evidence());
    try {
      Files.createDirectories(draftsDir);
      Path draft = draftsDir.resolve(name);
      Files.writeString(draft, body);
      jdbc.sql("UPDATE audit.violation SET draft_path = :path WHERE id = :id")
          .param("path", draft.toString())
          .param("id", violation.id())
          .update();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
