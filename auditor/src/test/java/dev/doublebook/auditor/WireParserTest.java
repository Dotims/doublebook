package dev.doublebook.auditor;

import static org.assertj.core.api.Assertions.assertThat;

import dev.doublebook.auditor.WireEntry.Answer;
import dev.doublebook.auditor.WireEntry.Attempt;
import dev.doublebook.auditor.WireEntry.Count;
import dev.doublebook.auditor.WireEntry.Operation;
import dev.doublebook.auditor.WireEntry.Session;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class WireParserTest {

  private static final String EDGE = "5b1f0c1e-7a34-4c57-9d6b-0f2a8c3d4e10";
  private static final String SESSION = "9f86d081884c7d659a2feaa0c55ad015";
  private static final UUID HOLD = UUID.fromString("019b4c2e-2a10-7c21-9d32-2e43f54a65b7");
  private static final UUID PURCHASE = UUID.fromString("019b4c2e-3b20-7d31-ae42-3f53a64b75c8");
  private static final UUID TICKET = UUID.fromString("019b4c2e-4c30-7e41-bf52-4a63b75c86d9");
  private static final UUID TICKET_2 = UUID.fromString("019b4c2e-4c30-7e41-bf52-4a63b75c86da");

  private static final UUID OTHER_HOLD = UUID.fromString("019b4c2e-5d40-7f51-8063-5b74c86d97ea");

  private static final int HOLD_LINE = 2;
  private static final int CHECKOUT_LINE = 4;
  private static final int LOOK_LINE = 6;
  private static final int RELEASE_LINE = 7;

  /** The edge shares no code with the auditor. Its test reads the same file. */
  @Test
  void examplesInTheSpecificationAreUnderstood() throws IOException {
    assertThat(examples().stream().map(WireParserTest::parse))
        .containsExactly(
            new Count(EDGE, 0, at(0), false),
            new Attempt(
                EDGE,
                1,
                false,
                201,
                new Session(
                    SESSION,
                    UUID.fromString("019b4c2e-1f00-7a11-8b22-1c33d44e55f6"),
                    Instant.parse("2026-12-24T05:00:01.123456Z"))),
            new Attempt(EDGE, 2, true, 201, hold(List.of(11, 12), null)),
            new Attempt(EDGE, 3, true, 409, null),
            new Attempt(
                EDGE,
                4,
                true,
                201,
                new Answer(
                    EDGE,
                    4,
                    at(4),
                    Operation.CHECKOUT,
                    SESSION,
                    "key-buy-1",
                    null,
                    HOLD,
                    PURCHASE,
                    null,
                    null,
                    null)),
            new Attempt(EDGE, 5, true, 0, null),
            new Attempt(
                EDGE,
                6,
                false,
                200,
                new Answer(
                    EDGE,
                    6,
                    at(6),
                    Operation.LOOK,
                    SESSION,
                    null,
                    7L,
                    HOLD,
                    PURCHASE,
                    List.of(11, 12),
                    List.of(TICKET, TICKET_2),
                    null)),
            new Attempt(
                EDGE,
                7,
                true,
                204,
                new Answer(
                    EDGE,
                    7,
                    at(7),
                    Operation.RELEASE,
                    SESSION,
                    null,
                    null,
                    OTHER_HOLD,
                    null,
                    null,
                    null,
                    null)),
            new Count(EDGE, 7, at(8), false),
            new Count(EDGE, 7, at(9), true));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "\\\"seats\\\":[11,12] | \\\"seats\\\":[11,13] | names other seats",
        "\\\"seats\\\":[11,12] | \\\"seats\\\":[11] | names other seats",
        "\\\"eventId\\\":7 | \\\"eventId\\\":8 | names another event",
        "\\\"holdId\\\" | \\\"id\\\" | names no hold",
        "{\\\"holdId\\\" | <html>\\\"holdId\\\" | names no hold"
      })
  void holdThatIsNotWhatWasAskedForDoesNotFit(String told, String instead, String misfit)
      throws IOException {
    assertThat(answer(HOLD_LINE, told, instead).misfit()).isEqualTo(misfit);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "\\\"purchaseId\\\":\\\"019b | \\\"purchaseId\\\":\\\"119b | names another purchase",
        "\\\"eventId\\\":7,\\\"seatNo\\\":12 | \\\"eventId\\\":8,\\\"seatNo\\\":12"
            + " | names tickets for 2 events",
        "\\\"seatNo\\\":12 | \\\"seatNo\\\":null | names no ticket",
        "\\\"tickets\\\" | \\\"items\\\" | names no ticket",
        "\\\"purchaseId\\\" | \\\"id\\\" | names no purchase"
      })
  void purchaseThatIsNotWhatWasAskedForDoesNotFit(String told, String instead, String misfit)
      throws IOException {
    assertThat(answer(LOOK_LINE, told, instead).misfit()).isEqualTo(misfit);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "\\\"holdId\\\":\\\"019b | \\\"holdId\\\":\\\"119b | names another hold",
        "\\\"PENDING\\\",\\\"amountCents\\\" | \\\"PAID\\\",\\\"amountCents\\\" | names no ticket"
      })
  void purchaseThatIsNotForTheHoldDoesNotFit(String told, String instead, String misfit)
      throws IOException {
    assertThat(answer(CHECKOUT_LINE, told, instead).misfit()).isEqualTo(misfit);
  }

  /** Legal spellings that the core understands. A visitor must not be able to frame it. */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "{\\\"seats\\\":[12,11,12]}",
        "\uFEFF{\\\"seats\\\":[12,11]}",
        "{\\\"\\\\u0073eats\\\":[12,11],\\\"note\\\":\\\"[13]\\\"}"
      })
  void spellingOfTheRequestDoesNotMatter(String request) throws IOException {
    assertThat(answer(HOLD_LINE, "{\\\"seats\\\":[12,11]}", request))
        .isEqualTo(hold(List.of(11, 12), null));
  }

  /** The core ignores it there, so a visitor could send the key of a hold and accuse the sale. */
  @Test
  void keyOfARequestThatNeedsNoneMeansNothing() throws IOException {
    for (int line : List.of(RELEASE_LINE, LOOK_LINE)) {
      assertThat(answer(line, "\"key\":null", "\"key\":\"key-hold-1\"").key()).isNull();
    }
  }

  @Test
  void requestThatTheAuditorCannotReadIsNoEvidence() throws IOException {
    assertThat(answer(HOLD_LINE, "{\\\"seats\\\":[12,11]}", "seats=12,11")).isNull();
  }

  private static Answer answer(int line, String told, String instead) throws IOException {
    String example = examples().get(line);
    assertThat(example).contains(told);
    return (Answer) ((Attempt) parse(example.replace(told, instead))).told();
  }

  private static Answer hold(List<Integer> seats, String misfit) {
    return new Answer(
        EDGE, 2, at(2), Operation.HOLD, SESSION, "key-hold-1", 7L, HOLD, null, seats, null, misfit);
  }

  private static List<String> examples() throws IOException {
    return Files.readAllLines(
        Path.of(System.getProperty("doublebook.rootDir"), "docs/spec/wire-log.jsonl"));
  }

  private static WireEntry parse(String line) {
    return WireParser.parse(line.getBytes(StandardCharsets.UTF_8));
  }

  private static Instant at(int second) {
    return Instant.parse("2026-12-23T17:00:00.123456Z").plusSeconds(second);
  }
}
