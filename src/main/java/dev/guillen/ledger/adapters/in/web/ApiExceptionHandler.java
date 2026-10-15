package dev.guillen.ledger.adapters.in.web;

import dev.guillen.ledger.domain.ErrorCode;
import dev.guillen.ledger.domain.LedgerException;
import java.util.List;
import java.util.Map;
import org.apache.tomcat.util.http.InvalidParameterException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** Turns every failure into an RFC 9457 problem with a stable {@code code}. */
@RestControllerAdvice
class ApiExceptionHandler extends ResponseEntityExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

  private final TraceIds traceIds;
  private final long maxRequestBodyBytes;

  ApiExceptionHandler(
      TraceIds traceIds, @Value("${ledger.http.max-request-body:64KB}") DataSize maxRequestBody) {
    this.traceIds = traceIds;
    this.maxRequestBodyBytes = maxRequestBody.toBytes();
  }

  @ExceptionHandler(LedgerException.class)
  ResponseEntity<ProblemDetail> handleLedger(LedgerException ex) {
    HttpStatus status = ErrorStatus.of(ex.code());
    return ResponseEntity.status(status)
        .body(Problems.of(status, ex.code().name(), ex.getMessage(), traceIds.current()));
  }

  /**
   * Lock or statement timeouts, deadlock victims and an exhausted connection pool are temporary.
   * The transaction rolled back (including its idempotency key), so the client can safely retry
   * with the same key.
   */
  @ExceptionHandler({TransientDataAccessException.class, CannotGetJdbcConnectionException.class})
  ResponseEntity<ProblemDetail> handleTransient(DataAccessException ex) {
    log.warn("Transient database failure, asking the client to retry: {}", ex.getMessage());
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .header(HttpHeaders.RETRY_AFTER, "1")
        .body(
            Problems.of(
                HttpStatus.SERVICE_UNAVAILABLE,
                "TEMPORARILY_UNAVAILABLE",
                "The ledger is busy; retry shortly with the same Idempotency-Key",
                traceIds.current()));
  }

  @ExceptionHandler(ContentTooLargeException.class)
  ResponseEntity<ProblemDetail> handleContentTooLarge(ContentTooLargeException ex) {
    return contentTooLarge(ex);
  }

  /**
   * Tomcat parses the query string and form parameters when Spring MVC first asks for one, and
   * refuses a malformed escape, more parameters than it allows, or a form body over the limit. Each
   * is the client's mistake, never a server error.
   */
  @ExceptionHandler(InvalidParameterException.class)
  ResponseEntity<ProblemDetail> handleInvalidParameter(InvalidParameterException ex) {
    if (ex.getErrorCode() == HttpStatus.CONTENT_TOO_LARGE.value()) {
      return contentTooLarge(new ContentTooLargeException(maxRequestBodyBytes));
    }
    return ResponseEntity.badRequest()
        .body(validationProblem("The query string or the form parameters cannot be parsed"));
  }

  @ExceptionHandler(Exception.class)
  ResponseEntity<ProblemDetail> handleUnexpected(Exception ex) {
    log.error("Unhandled exception", ex);
    return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
        .body(
            Problems.of(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "INTERNAL_ERROR",
                "An unexpected error occurred",
                traceIds.current()));
  }

  @Override
  protected ResponseEntity<Object> handleMethodArgumentNotValid(
      MethodArgumentNotValidException ex,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    List<Map<String, String>> errors =
        ex.getBindingResult().getFieldErrors().stream()
            .map(
                error ->
                    Map.of(
                        "field",
                        error.getField(),
                        "message",
                        String.valueOf(error.getDefaultMessage())))
            .toList();
    ProblemDetail problem = validationProblem("Request body failed validation");
    problem.setProperty("errors", errors);
    return ResponseEntity.badRequest().body(problem);
  }

  @Override
  protected ResponseEntity<Object> handleHandlerMethodValidationException(
      HandlerMethodValidationException ex,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    List<Map<String, String>> errors =
        ex.getParameterValidationResults().stream()
            .flatMap(
                (ParameterValidationResult result) ->
                    result.getResolvableErrors().stream()
                        .map(
                            error ->
                                Map.of(
                                    "field",
                                    String.valueOf(result.getMethodParameter().getParameterName()),
                                    "message",
                                    String.valueOf(error.getDefaultMessage()))))
            .toList();
    ProblemDetail problem = validationProblem("Request parameters failed validation");
    problem.setProperty("errors", errors);
    return ResponseEntity.badRequest().body(problem);
  }

  @Override
  protected ResponseEntity<Object> handleHttpMessageNotReadable(
      HttpMessageNotReadableException ex,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    // A body without a Content-Length that grew past the limit fails while it is being parsed.
    for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
      if (cause instanceof ContentTooLargeException tooLarge) {
        return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE)
            .body(contentTooLarge(tooLarge).getBody());
      }
    }
    return ResponseEntity.badRequest()
        .body(validationProblem("Request body is missing or is not valid JSON for this operation"));
  }

  @Override
  protected ResponseEntity<Object> handleTypeMismatch(
      TypeMismatchException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
    String name = ex.getPropertyName() == null ? "parameter" : ex.getPropertyName();
    return ResponseEntity.badRequest().body(validationProblem("Invalid value for " + name));
  }

  /** Adds {@code code} and {@code traceId} to the problems Spring MVC builds itself (404, 405…). */
  @Override
  protected ResponseEntity<Object> handleExceptionInternal(
      Exception ex, Object body, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
    if (body == null && ex instanceof ErrorResponse errorResponse) {
      body = errorResponse.getBody(); // Spring passes null and builds the problem later
    }
    if (body instanceof ProblemDetail problem
        && (problem.getProperties() == null || !problem.getProperties().containsKey("code"))) {
      String code =
          status.value() == 400
              ? ErrorCode.VALIDATION_FAILED.name()
              : HttpStatus.valueOf(status.value()).name();
      Problems.decorate(problem, code, traceIds.current());
    }
    return super.handleExceptionInternal(ex, body, headers, status, request);
  }

  private ResponseEntity<ProblemDetail> contentTooLarge(ContentTooLargeException ex) {
    return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE)
        .body(
            Problems.of(
                HttpStatus.CONTENT_TOO_LARGE,
                ContentTooLargeException.CODE,
                ex.getMessage(),
                traceIds.current()));
  }

  private ProblemDetail validationProblem(String detail) {
    return Problems.of(
        HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED.name(), detail, traceIds.current());
  }
}
