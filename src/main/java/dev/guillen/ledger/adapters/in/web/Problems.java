package dev.guillen.ledger.adapters.in.web;

import java.net.URI;
import java.util.Locale;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;

/**
 * Builds RFC 9457 problem details with the service's {@code code} and {@code traceId} extensions.
 */
final class Problems {

  static final String TYPE_BASE = "https://ledger.guillen.dev/problems/";

  private Problems() {}

  static ProblemDetail of(HttpStatusCode status, String code, String detail, String traceId) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
    decorate(problem, code, traceId);
    return problem;
  }

  static void decorate(ProblemDetail problem, String code, String traceId) {
    problem.setType(URI.create(TYPE_BASE + code.toLowerCase(Locale.ROOT).replace('_', '-')));
    problem.setTitle(title(code));
    problem.setProperty("code", code);
    if (traceId != null) {
      problem.setProperty("traceId", traceId);
    }
  }

  /** {@code INSUFFICIENT_FUNDS} → {@code Insufficient funds}. */
  static String title(String code) {
    String words = code.toLowerCase(Locale.ROOT).replace('_', ' ');
    return Character.toUpperCase(words.charAt(0)) + words.substring(1);
  }
}
