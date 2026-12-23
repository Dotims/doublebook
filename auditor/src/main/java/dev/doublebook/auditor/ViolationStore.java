package dev.doublebook.auditor;

import com.fasterxml.jackson.annotation.JsonRawValue;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Records each violation once, with a copy of the facts taken at the moment of detection. */
public final class ViolationStore {

  public record Violation(
      long id,
      String invariant,
      String checkId,
      String subject,
      String message,
      OffsetDateTime detectedAt,
      @JsonRawValue String details,
      @JsonRawValue String evidence,
      String draftPath) {}

  private final JdbcClient jdbc;
  private final Path draftsDir;

  ViolationStore(JdbcClient jdbc, Path draftsDir) {
    this.jdbc = jdbc;
    this.draftsDir = draftsDir;
  }

  /** Returns true if this violation is new. */
  boolean record(Finding finding) {
    boolean known =
        jdbc.sql("SELECT count(*) FROM audit.violation WHERE check_id = :c AND subject = :s")
                .param("c", finding.checkId())
                .param("s", finding.subject())
                .query(Integer.class)
                .single()
            > 0;
    if (known) {
      return false;
    }
    String evidence = freeze(finding);
    Optional<Long> id =
        jdbc.sql(
                """
                INSERT INTO audit.violation (invariant, check_id, subject, message, details,
                                             evidence)
                VALUES (:invariant, :checkId, :subject, :message, CAST(:details AS jsonb),
                        CAST(:evidence AS jsonb))
                ON CONFLICT (check_id, subject) DO NOTHING
                RETURNING id
                """)
            .param("invariant", finding.invariant())
            .param("checkId", finding.checkId())
            .param("subject", finding.subject())
            .param("message", finding.message())
            .param("details", finding.detailsJson())
            .param("evidence", evidence)
            .query(Long.class)
            .optional();
    id.ifPresent(violationId -> writeDraft(violationId, finding, evidence));
    return id.isPresent();
  }

  List<Violation> all() {
    return jdbc.sql(
            """
            SELECT id, invariant, check_id, subject, message, detected_at, details::text AS details,
                   evidence::text AS evidence, draft_path
              FROM audit.violation
             ORDER BY id
            """)
        .query(Violation.class)
        .list();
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
                     'events', (SELECT coalesce(jsonb_agg(to_jsonb(d) ORDER BY d.id), '[]')
                                  FROM (SELECT * FROM domain_event
                                         WHERE event_id = :e AND seat_no = :n
                                         ORDER BY id DESC LIMIT 50) d))::text
            """)
        .param("e", finding.eventId())
        .param("n", finding.seatNo())
        .query(String.class)
        .single();
  }

  private void writeDraft(long id, Finding finding, String evidence) {
    String name = "incident-draft-%04d-%s.md".formatted(id, finding.invariant());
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
                id,
                finding.invariant(),
                finding.invariant(),
                finding.checkId(),
                finding.subject(),
                finding.message(),
                finding.detailsJson(),
                evidence);
    try {
      Files.createDirectories(draftsDir);
      Path draft = draftsDir.resolve(name);
      Files.writeString(draft, body);
      jdbc.sql("UPDATE audit.violation SET draft_path = :path WHERE id = :id")
          .param("path", draft.toString())
          .param("id", id)
          .update();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
