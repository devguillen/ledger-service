package dev.guillen.ledger.adapters.in.web;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Writes problem details from servlet-level code (security filters) that bypasses Spring MVC. */
@Component
class ProblemResponseWriter {

  private final JsonMapper json;
  private final TraceIds traceIds;

  ProblemResponseWriter(JsonMapper json, TraceIds traceIds) {
    this.json = json;
    this.traceIds = traceIds;
  }

  void write(HttpServletResponse response, HttpStatus status, String code, String detail)
      throws IOException {
    ProblemDetail problem = Problems.of(status, code, detail, traceIds.current());
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("type", problem.getType().toString());
    body.put("title", problem.getTitle());
    body.put("status", problem.getStatus());
    body.put("detail", problem.getDetail());
    if (problem.getProperties() != null) {
      body.putAll(problem.getProperties());
    }
    response.setStatus(status.value());
    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    // Raw UTF-8 bytes: the servlet writer would default to ISO-8859-1.
    response.getOutputStream().write(json.writeValueAsBytes(body));
  }
}
