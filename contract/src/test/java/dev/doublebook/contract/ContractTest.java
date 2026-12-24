package dev.doublebook.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.net.ssl.SSLSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ContractTest {

  private static final String TICKET =
      "[{\"ticketId\":\"01a2a5e1-67b0-73a7-9a34-b41113790241\",\"eventId\":19,\"seatNo\":1,\"status\":\"VALID\"}]";

  @Test
  void answerThatFitsIsAccepted() {
    assertThatCode(() -> check("GET /api/v1/tickets", 200, "application/json", TICKET))
        .doesNotThrowAnyException();
    assertThatCode(() -> check("DELETE /api/v1/holds/x", 204, "", "")).doesNotThrowAnyException();
    assertThat(Contract.requests())
        .contains("GET /api/v1/tickets", "DELETE /api/v1/holds/{holdId}");
  }

  /** The same answer with one thing changed at a time. */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "GET /api/v1/tickets | 418 | application/json | [] | this status is not described",
        "GET /api/v1/tickets | 200 | text/plain | [] | the type text/plain is not described",
        "GET /api/v1/tickets | 200 | application/json | {} | array expected",
        "GET /api/v1/tickets | 200 | application/json | [ | this is not JSON",
        "GET /api/v1/tickets | 200 | application/json | [{\"seatNo\":1}] | ticketId",
        "DELETE /api/v1/holds/x | 204 | application/json | {} | no body is described",
        "GET /api/v1/nothing | 200 | application/json | [] | does not know this request",
        "GET /api/v1/events/x | 200 | application/json | [] | does not know this request",
        "PUT /api/v1/tickets | 200 | application/json | [] | does not know this request",
        "PUT /api/v1/tickets | 405 | application/json | {} | this is no problem document",
      })
  void answerThatDoesNotFitIsRefused(
      String request, int status, String type, String body, String because) {
    assertThatThrownBy(() -> check(request, status, type, body))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining(because);
  }

  @Test
  void valueAndFieldThatAreNotDescribedAreRefused() {
    for (String wrong :
        List.of(
            TICKET.replace("VALID", "LOST"),
            TICKET.replace("\"seatNo\":1", "\"seatNo\":\"1\""),
            TICKET.replace("\"seatNo\":1", "\"seatNo\":1,\"row\":4"),
            TICKET.replace("01a2a5e1-67b0", "not-a-uuid"))) {
      assertThatThrownBy(() -> check("GET /api/v1/tickets", 200, "application/json", wrong))
          .isInstanceOf(AssertionError.class);
    }
  }

  @Test
  void errorNeedsACodeThatBelongsToTheRequest() {
    String problem = "{\"title\":\"Conflict\",\"status\":409,\"detail\":\"No\",\"code\":\"%s\"}";
    String holds = "POST /api/v1/events/1/holds";

    assertThatCode(
            () -> check(holds, 409, "application/problem+json", problem.formatted("HOLD_LIMIT")))
        .doesNotThrowAnyException();
    assertThatThrownBy(
            () -> check(holds, 409, "application/problem+json", problem.formatted("HOLD_LOST")))
        .hasMessageContaining("HOLD_LOST");
  }

  private static void check(String request, int status, String type, String body) {
    String[] parts = request.split(" ");
    Contract.check(parts[0], parts[1], new Answer(status, type, body));
  }

  private record Answer(int statusCode, String type, String body) implements HttpResponse<String> {
    @Override
    public HttpHeaders headers() {
      return HttpHeaders.of(
          type == null ? Map.of() : Map.of("Content-Type", List.of(type)), (name, value) -> true);
    }

    @Override
    public HttpRequest request() {
      throw new UnsupportedOperationException();
    }

    @Override
    public Optional<HttpResponse<String>> previousResponse() {
      return Optional.empty();
    }

    @Override
    public Optional<SSLSession> sslSession() {
      return Optional.empty();
    }

    @Override
    public URI uri() {
      throw new UnsupportedOperationException();
    }

    @Override
    public HttpClient.Version version() {
      return HttpClient.Version.HTTP_1_1;
    }
  }
}
