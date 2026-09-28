package dev.guillen.ledger.adapters.in.web;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** The current trace id, so clients can quote it when reporting a problem. */
@Component
class TraceIds {

  private final ObjectProvider<Tracer> tracer;

  TraceIds(ObjectProvider<Tracer> tracer) {
    this.tracer = tracer;
  }

  String current() {
    Tracer current = tracer.getIfAvailable();
    Span span = current == null ? null : current.currentSpan();
    return span == null ? null : span.context().traceId();
  }
}
