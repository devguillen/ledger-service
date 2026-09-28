package dev.guillen.ledger.adapters.out.outbox;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publishes committed outbox rows to Kafka, oldest first, at least once. Rows are claimed with
 * {@code FOR UPDATE SKIP LOCKED}, so several instances can relay concurrently without sending the
 * same row twice in normal operation. A failed send stops the batch so later events of the same
 * aggregate are not published ahead of it; the row is retried on the next run.
 */
@Component
public class OutboxRelay {

  private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
  private static final int MAX_ERROR_LENGTH = 1_000;

  private final JdbcClient jdbc;
  private final TransactionTemplate transactions;
  private final EventSender sender;
  private final OutboxProperties properties;
  private final JsonMapper json;
  private final Clock clock;

  OutboxRelay(
      JdbcClient jdbc,
      TransactionTemplate transactions,
      EventSender sender,
      OutboxProperties properties,
      JsonMapper json,
      MeterRegistry meters,
      Clock clock) {
    this.jdbc = jdbc;
    this.transactions = transactions;
    this.sender = sender;
    this.properties = properties;
    this.json = json;
    this.clock = clock;
    // Read on scrape (cheap: partial index on unpublished rows), so it is never stale.
    Gauge.builder("ledger.outbox.pending", this, OutboxRelay::countPending)
        .description("Outbox events committed but not yet published")
        .strongReference(true)
        .register(meters);
  }

  private record Row(
      UUID id,
      String aggregateType,
      UUID aggregateId,
      String eventType,
      String payload,
      Instant createdAt) {}

  record EventEnvelope(
      UUID eventId,
      String eventType,
      Instant occurredAt,
      String aggregateType,
      UUID aggregateId,
      JsonNode data) {}

  /** Publishes one batch; returns how many events were published. */
  public int relayBatch() {
    Integer published = transactions.execute(status -> publish(claimBatch()));
    return published == null ? 0 : published;
  }

  private List<Row> claimBatch() {
    return jdbc.sql(
            """
            SELECT id, aggregate_type, aggregate_id, event_type, payload::text AS payload, created_at
            FROM outbox_events
            WHERE published_at IS NULL
            ORDER BY created_at, id
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """)
        .param("limit", properties.batchSize())
        .query(OutboxRelay::map)
        .list();
  }

  /**
   * Sends the whole batch at once (the idempotent producer keeps per-partition order), then waits
   * for acknowledgements in order. Only the acknowledged prefix is marked published; anything after
   * the first failure is sent again on the next run, which at-least-once delivery allows.
   */
  private int publish(List<Row> rows) {
    List<CompletableFuture<?>> acks = new ArrayList<>(rows.size());
    for (Row row : rows) {
      acks.add(sendSafely(row));
    }
    List<UUID> acknowledged = new ArrayList<>(rows.size());
    for (int i = 0; i < rows.size(); i++) {
      try {
        acks.get(i).get(properties.sendTimeout().toMillis(), TimeUnit.MILLISECONDS);
        acknowledged.add(rows.get(i).id());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        markFailed(rows.get(i), e);
        break;
      } catch (ExecutionException e) {
        markFailed(rows.get(i), e.getCause() instanceof Exception cause ? cause : e);
        break;
      } catch (TimeoutException e) {
        markFailed(rows.get(i), e);
        break;
      }
    }
    if (!acknowledged.isEmpty()) {
      jdbc.sql(
              "UPDATE outbox_events SET published_at = :now, attempts = attempts + 1 "
                  + "WHERE id IN (:ids)")
          .param("now", clock.instant().atOffset(ZoneOffset.UTC))
          .param("ids", acknowledged)
          .update();
    }
    return acknowledged.size();
  }

  private CompletableFuture<?> sendSafely(Row row) {
    try {
      return sender.send(record(row));
    } catch (RuntimeException e) {
      return CompletableFuture.failedFuture(e);
    }
  }

  private ProducerRecord<String, String> record(Row row) {
    var envelope =
        new EventEnvelope(
            row.id(),
            row.eventType(),
            row.createdAt(),
            row.aggregateType(),
            row.aggregateId(),
            json.readTree(row.payload()));
    var record =
        new ProducerRecord<>(
            properties.topic(), row.aggregateId().toString(), json.writeValueAsString(envelope));
    record.headers().add("event-id", row.id().toString().getBytes(StandardCharsets.UTF_8));
    record.headers().add("event-type", row.eventType().getBytes(StandardCharsets.UTF_8));
    return record;
  }

  private void markFailed(Row row, Exception error) {
    log.warn("Publishing outbox event {} failed; will retry", row.id(), error);
    String message = String.valueOf(error.getMessage());
    jdbc.sql("UPDATE outbox_events SET attempts = attempts + 1, last_error = :error WHERE id = :id")
        .param("error", message.substring(0, Math.min(message.length(), MAX_ERROR_LENGTH)))
        .param("id", row.id())
        .update();
  }

  private double countPending() {
    return jdbc.sql("SELECT count(*) FROM outbox_events WHERE published_at IS NULL")
        .query(Long.class)
        .single();
  }

  private static Row map(ResultSet rs, int rowNum) throws SQLException {
    return new Row(
        rs.getObject("id", UUID.class),
        rs.getString("aggregate_type"),
        rs.getObject("aggregate_id", UUID.class),
        rs.getString("event_type"),
        rs.getString("payload"),
        rs.getObject("created_at", OffsetDateTime.class).toInstant());
  }
}
