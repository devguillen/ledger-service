package dev.guillen.ledger.adapters.in.web;

import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The servlet container's error page, for failures outside Spring MVC (a URL that Spring Security's
 * firewall rejects, for example). It answers with the same RFC 9457 problems as the rest of the API
 * instead of Spring Boot's default error body. Requested directly, {@code /error} is a route that
 * does not exist: it renders failures, it is not one.
 */
@Hidden // the container's error page, not an operation of the API
@RestController
class ProblemErrorController implements ErrorController {

  private final TraceIds traceIds;

  ProblemErrorController(TraceIds traceIds) {
    this.traceIds = traceIds;
  }

  @RequestMapping("/error")
  ResponseEntity<ProblemDetail> error(HttpServletRequest request) {
    HttpStatus status =
        request.getDispatcherType() == DispatcherType.ERROR
            ? statusOf(request)
            : HttpStatus.NOT_FOUND;
    String code =
        switch (status) {
          case BAD_REQUEST -> "VALIDATION_FAILED";
          case INTERNAL_SERVER_ERROR -> "INTERNAL_ERROR";
          default -> status.name();
        };
    String detail =
        status.is5xxServerError()
            ? "An unexpected error occurred"
            : "The request was rejected: " + status.getReasonPhrase();
    return ResponseEntity.status(status)
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(Problems.of(status, code, detail, traceIds.current()));
  }

  private static HttpStatus statusOf(HttpServletRequest request) {
    Object code = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
    HttpStatus status = code instanceof Integer value ? HttpStatus.resolve(value) : null;
    return status == null ? HttpStatus.INTERNAL_SERVER_ERROR : status;
  }
}
