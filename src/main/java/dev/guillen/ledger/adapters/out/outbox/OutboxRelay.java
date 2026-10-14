package dev.guillen.ledger.adapters.out.outbox;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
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
 * Publishes committed outbox rows to Kafka in insertion order, at least once.
 *
 * <p>Every replica runs a relay, but only one publishes at a time: a batch starts by taking a
 * transaction-scoped advisory lock, and a relay that does not get it stands down until its next
 * poll. Two relays publishing at once could deliver an aggregate's later event before the earlier
 * one that the other relay still holds. If the publishing replica dies, its lock goes with its
 * connection and another replica takes over.
 */
@Component
public class OutboxRelay {

  private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
  private static final int MAX_ERROR_LENGTH = 1_000;

  /** Advisory lock key that serializes relays across replicas ("LEDGEROB" in ASCII). */
  private static final long RELAY_LOCK = 0x4C45_4447_4552_4F42L;

  private final JdbcClient jdbc;
  private final TransactionTemplate transactions;
  private final EventSender sender;
  private final OutboxProperties properties;
  private final JsonMapper json;
  private final Clock clock;
  private final OutboxBacklog backlog;

  OutboxRelay(
      JdbcClient jdbc,
      TransactionTemplate transactions,
      EventSender sender,
      OutboxProperties properties,
      JsonMapper json,
      OutboxBacklog backlog,
      Clock clock) {
    this.jdbc = jdbc;
    this.transactions = transactions;
    this.sender = sender;
    this.properties = properties;
    this.json = json;
    this.clock = clock;
    this.backlog = backlog;
  }

  private record Row(
      UUID id,
      String aggregateType,
      UUID aggregateId,
      String eventType,
      String payload,
      Instant createdAt) {}

  /** Version of the envelope and payload shapes; bumped on any breaking change. */
  static final int SCHEMA_VERSION = 1;

  record EventEnvelope(
      UUID eventId,
      String eventType,
      int schemaVersion,
      Instant occurredAt,
      String aggregateType,
      UUID aggregateId,
      JsonNode data) {}

  /** Publishes one batch; returns how many events were published. */
  public int relayBatch() {
    Integer published =
        transactions.execute(
            status -> {
              int count = isTheOnlyRelay() ? publish(claimBatch()) : 0;
              backlog.observed(countPending(), oldestPending()); // sees this run's own updates
              return count;
            });
    return published == null ? 0 : published;
  }

  /** Held until this batch's transaction ends, whether it commits, fails or the replica dies. */
  private boolean isTheOnlyRelay() {
    return jdbc.sql("SELECT pg_try_advisory_xact_lock(:key)")
        .param("key", RELAY_LOCK)
        .query(Boolean.class)
        .single();
  }

  /**
   * Events written before the sequence existed have no {@code seq}; they are older than every
   * numbered event and go first, in creation order. {@code SKIP LOCKED} only matters while a
   * replica of an older version, which does not take the advisory lock, is still relaying during a
   * rolling deploy.
   */
  private List<Row> claimBatch() {
    return jdbc.sql(
            """
            SELECT id, aggregate_type, aggregate_id, event_type, payload::text AS payload, created_at
            FROM outbox_events
            WHERE published_at IS NULL
            ORDER BY seq NULLS FIRST, created_at, id
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """)
        .param("limit", properties.batchSize())
        .query(OutboxRelay::map)
        .list();
  }

  /**
   * Hands the batch to the producer without waiting per event, then collects acknowledgements
   * against one deadline for the whole batch.
   *
   * <ul>
   *   <li>A send that fails synchronously (e.g. no metadata because the broker is down) stops the
   *       batch: the next sends would block the same way.
   *   <li>A later failure holds back the rest of <em>that aggregate's</em> events in the batch, so
   *       they are re-sent after the failed one instead of overtaking it; other aggregates keep
   *       flowing.
   *   <li>Only acknowledged events are marked published, so delivery stays at least once.
   * </ul>
   */
  private int publish(List<Row> rows) {
    List<Row> sent = new ArrayList<>(rows.size());
    List<CompletableFuture<?>> acks = new ArrayList<>(rows.size());
    for (Row row : rows) {
      CompletableFuture<?> ack;
      try {
        ack = sender.send(record(row));
      } catch (RuntimeException e) {
        markFailed(row, e);
        break;
      }
      if (ack.isCompletedExceptionally()) {
        markFailed(row, failureOf(ack));
        break;
      }
      sent.add(row);
      acks.add(ack);
    }

    long deadline = System.nanoTime() + properties.sendTimeout().toNanos();
    Set<UUID> failedAggregates = new HashSet<>();
    List<UUID> acknowledged = new ArrayList<>(sent.size());
    for (int i = 0; i < sent.size(); i++) {
      Row row = sent.get(i);
      if (failedAggregates.contains(row.aggregateId())) {
        continue; // an earlier event of this aggregate failed; keep order by retrying both later
      }
      try {
        acks.get(i).get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        acknowledged.add(row.id());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        markFailed(row, e);
        break;
      } catch (ExecutionException | TimeoutException e) {
        failedAggregates.add(row.aggregateId());
        markFailed(row, e instanceof ExecutionException failure ? unwrap(failure) : e);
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

  private static Exception failureOf(CompletableFuture<?> failed) {
    try {
      failed.join();
      return new IllegalStateException("future reported failure but completed");
    } catch (CompletionException | CancellationException e) {
      return e.getCause() instanceof Exception cause ? cause : e;
    }
  }

  private static Exception unwrap(ExecutionException e) {
    return e.getCause() instanceof Exception cause ? cause : e;
  }

  private ProducerRecord<String, String> record(Row row) {
    var envelope =
        new EventEnvelope(
            row.id(),
            row.eventType(),
            SCHEMA_VERSION,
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

  private long countPending() {
    return jdbc.sql("SELECT count(*) FROM outbox_events WHERE published_at IS NULL")
        .query(Long.class)
        .single();
  }

  /** When the event at the head of the queue was written; null when nothing is pending. */
  private Instant oldestPending() {
    return jdbc.sql(
            """
            SELECT created_at FROM outbox_events
            WHERE published_at IS NULL
            ORDER BY seq NULLS FIRST, created_at, id
            LIMIT 1
            """)
        .query(OffsetDateTime.class)
        .optional()
        .map(OffsetDateTime::toInstant)
        .orElse(null);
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
