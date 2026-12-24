package dev.doublebook.edge;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** What Spring refuses before a controller sees it, in the form that every other error has. */
@RestControllerAdvice
class Refusals {

  @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
  void method(HttpRequestMethodNotSupportedException e, HttpServletResponse response)
      throws IOException {
    e.getHeaders().forEach((name, values) -> response.setHeader(name, String.join(", ", values)));
    Problems.write(
        response,
        HttpStatus.METHOD_NOT_ALLOWED,
        "METHOD_NOT_ALLOWED",
        "This address does not take this method");
  }

  @ExceptionHandler(MethodArgumentTypeMismatchException.class)
  void value(HttpServletResponse response) throws IOException {
    Problems.write(response, HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Request is not valid");
  }
}
