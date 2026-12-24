package dev.doublebook.core.api;

import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.util.DisconnectedClientHelper;

@RestControllerAdvice
class ApiExceptionHandler extends ResponseEntityExceptionHandler {

  /** The wait for a lock, or a pause inside a transaction, took too long. */
  private static final Set<String> OUT_OF_TIME = Set.of("55P03", "25P03");

  private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

  @ExceptionHandler(ApiException.class)
  ProblemDetail handle(ApiException e) {
    ProblemDetail problem = problem(e.status(), e.code(), e.getMessage());
    e.details().forEach(problem::setProperty);
    return problem;
  }

  /** Nobody can say whether the request took effect, but its key makes it safe to repeat it. */
  @ExceptionHandler({
    DataAccessResourceFailureException.class,
    TransientDataAccessException.class,
    CannotCreateTransactionException.class,
    TransactionSystemException.class
  })
  ResponseEntity<ProblemDetail> noDatabase(Exception e) {
    log.warn("The database did not answer: {}", e.toString());
    ProblemDetail problem =
        problem(
            HttpStatus.SERVICE_UNAVAILABLE,
            "UNAVAILABLE",
            "No answer from the database. Repeat the request with the same Idempotency-Key");
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .header(HttpHeaders.RETRY_AFTER, "1")
        .body(problem);
  }

  @ExceptionHandler(UncategorizedSQLException.class)
  ResponseEntity<ProblemDetail> outOfTime(UncategorizedSQLException e) {
    return OUT_OF_TIME.contains(String.valueOf(e.getSQLException().getSQLState()))
        ? noDatabase(e)
        : ResponseEntity.internalServerError().body(unexpected(e));
  }

  /** What Spring refuses by itself. A client goes by the code, so these need one too. */
  @Override
  protected ResponseEntity<Object> handleExceptionInternal(
      Exception e, Object body, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
    ProblemDetail problem =
        switch (status.value()) {
          case 404 -> problem(status, "NOT_FOUND", "No such address");
          case 405 ->
              problem(status, "METHOD_NOT_ALLOWED", "This address does not take this method");
          case 415 -> problem(status, "NOT_JSON", "The body has to be JSON");
          default ->
              status.is4xxClientError()
                  ? problem(status, "INVALID_REQUEST", "Request is not valid")
                  : unexpected(e);
        };
    return new ResponseEntity<>(problem, headers, HttpStatusCode.valueOf(problem.getStatus()));
  }

  @ExceptionHandler(Exception.class)
  ProblemDetail unexpected(Exception e) {
    // A client that has hung up is no mistake of the sale.
    if (!DisconnectedClientHelper.isClientDisconnectedException(e)) {
      log.error("A request has failed", e);
    }
    return problem(
        HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "The sale has made a mistake");
  }

  private static ProblemDetail problem(HttpStatusCode status, String code, String detail) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
    problem.setProperty("code", code);
    return problem;
  }
}
