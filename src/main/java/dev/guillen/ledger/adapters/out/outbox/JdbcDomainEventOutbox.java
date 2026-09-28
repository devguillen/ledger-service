package dev.guillen.ledger.adapters.out.outbox;

import dev.guillen.ledger.application.port.DomainEventOutbox;
import dev.guillen.ledger.application.port.IdGenerator;
import dev.guillen.ledger.domain.event.DomainEvent;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Transactional outbox writer: the event row commits or rolls back with the business change. */
@Component
class JdbcDomainEventOutbox implements DomainEventOutbox {

  private final JdbcClient jdbc;
  private final JsonMapper json;
  private final IdGenerator ids;

  JdbcDomainEventOutbox(JdbcClient jdbc, JsonMapper json, IdGenerator ids) {
    this.jdbc = jdbc;
    this.json = json;
    this.ids = ids;
  }

  @Override
  public void append(DomainEvent event) {
    jdbc.sql(
            """
            INSERT INTO outbox_events (id, aggregate_type, aggregate_id, event_type, payload, created_at)
            VALUES (:id, :aggregateType, :aggregateId, :eventType, CAST(:payload AS jsonb), :createdAt)
            """)
        .param("id", ids.next())
        .param("aggregateType", event.aggregateType())
        .param("aggregateId", event.aggregateId())
        .param("eventType", event.eventType())
        .param("payload", json.writeValueAsString(event))
        .param("createdAt", event.occurredAt().atOffset(ZoneOffset.UTC))
        .update();
  }
}
