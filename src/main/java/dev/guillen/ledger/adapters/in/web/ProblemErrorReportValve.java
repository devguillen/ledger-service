package dev.guillen.ledger.adapters.in.web;

import java.io.IOException;
import java.io.PrintWriter;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ErrorReportValve;
import org.apache.coyote.ActionCode;
import org.springframework.http.HttpStatus;

/**
 * Tomcat's own error page, for requests it refuses before the application sees them (a malformed
 * URI, header or Content-Length): the API's RFC 9457 problem instead of an HTML page. Failures
 * inside the application never get here; {@link ProblemErrorController} renders those. Like the
 * page it replaces, it never names the server or its version.
 */
public class ProblemErrorReportValve extends ErrorReportValve {

  @Override
  protected void report(Request request, Response response, Throwable throwable) {
    int status = response.getStatus();
    if (status < 400 || response.getContentWritten() > 0 || !ioAllowed(response)) {
      return;
    }
    HttpStatus resolved = HttpStatus.resolve(status);
    String title = resolved == null ? "Error" : resolved.getReasonPhrase();
    String code =
        switch (status) {
          case 400 -> "VALIDATION_FAILED";
          case 500 -> "INTERNAL_ERROR";
          default -> resolved == null ? "ERROR" : resolved.name();
        };
    String detail =
        status >= 500 ? "An unexpected error occurred" : "The request was rejected: " + title;
    // Every value is a fixed ASCII phrase, so no JSON escaping is needed.
    String problem =
        "{\"type\":\"about:blank\",\"title\":\"%s\",\"status\":%d,\"detail\":\"%s\",\"code\":\"%s\"}"
            .formatted(title, status, detail, code);
    try {
      response.setContentType("application/problem+json");
      PrintWriter writer = response.getReporter();
      if (writer != null) {
        writer.write(problem);
        response.finishResponse();
      }
    } catch (IOException | IllegalStateException e) {
      // The connection is gone or the response was committed meanwhile; nothing more to send.
    }
  }

  private static boolean ioAllowed(Response response) {
    AtomicBoolean allowed = new AtomicBoolean(true);
    response.getCoyoteResponse().action(ActionCode.IS_IO_ALLOWED, allowed);
    return allowed.get();
  }
}
