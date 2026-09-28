package dev.guillen.ledger.adapters.out.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.support.IntegrationTest;
import dev.guillen.ledger.support.TestJwts;
import dev.guillen.ledger.support.TestcontainersConfig;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class OutboxRelayIT extends IntegrationTest {

  @Autowired OutboxRelay relay;
  @Autowired OutboxHousekeeping housekeeping;
  @Autowired OutboxProperties properties;
  @Autowired JdbcClient jdbc;
  @Autowired TransactionTemplate transactions;
  @Autowired JsonMapper json;
  @Autowired MeterRegistry meters;
  @Autowired Clock clock;

  private final String alice = TestJwts.wallet();

  @Test
  void aCommittedTransferIsPublishedToKafkaAsAnEnvelope() {
    UUID from = api().fundedAccount(alice, "BRL", 1_000);
    UUID to = api().openAccount(TestJwts.wallet(), "BRL").id();
    UUID transfer = api().transfer(alice, from, to, 250, "BRL").id();
    UUID eventId = outboxIdOf(transfer);

    drain();

    ConsumerRecord<String, String> record = consumeUntilKey(transfer.toString());
    assertThat(header(record, "event-id")).isEqualTo(eventId.toString());
    assertThat(header(record, "event-type")).isEqualTo("TransactionPosted");
    JsonNode envelope = json.readTree(record.value());
    assertThat(envelope.get("eventId").asString()).isEqualTo(eventId.toString());
    assertThat(envelope.get("eventType").asString()).isEqualTo("TransactionPosted");
    assertThat(envelope.get("aggregateType").asString()).isEqualTo("TRANSACTION");
    assertThat(envelope.get("aggregateId").asString()).isEqualTo(transfer.toString());
    assertThat(envelope.get("occurredAt").asString()).isNotBlank();
    JsonNode data = envelope.get("data");
    assertThat(data.get("type").asString()).isEqualTo("TRANSFER");
    assertThat(data.get("postings").valueStream().mapToLong(p -> p.get("amount").asLong()).sum())
        .isZero();
    assertThat(publishedAt(eventId)).isNotNull();
  }

  @Test
  void relayingAgainPublishesNothingNew() {
    api().openAccount(alice, "BRL");
    drain();

    assertThat(relay.relayBatch()).isZero();
    assertThat(meters.get("ledger.outbox.pending").gauge().value()).isZero();
  }

  @Test
  void aFailedSendIsRecordedAndRetriedLater() {
    drain();
    UUID account = api().openAccount(alice, "EUR").id();
    UUID eventId = outboxIdOf(account);
    var broken =
        new OutboxRelay(
            jdbc,
            transactions,
            record ->
                java.util.concurrent.CompletableFuture.failedFuture(
                    new IllegalStateException("broker unavailable")),
            properties,
            json,
            meters,
            clock);

    int published = broken.relayBatch();

    assertThat(published).isZero();
    Map<String, Object> row =
        jdbc.sql("SELECT attempts, last_error, published_at FROM outbox_events WHERE id = ?")
            .param(eventId)
            .query()
            .singleRow();
    assertThat(row.get("attempts")).isEqualTo(1);
    assertThat((String) row.get("last_error")).contains("broker unavailable");
    assertThat(row.get("published_at")).isNull();
    assertThat(meters.get("ledger.outbox.pending").gauge().value()).isGreaterThanOrEqualTo(1);

    drain();

    assertThat(publishedAt(eventId)).isNotNull();
  }

  @Test
  void housekeepingPurgesOnlyPublishedEventsOlderThanTheCutoff() {
    UUID published = outboxIdOf(api().openAccount(alice, "BRL").id());
    drain();
    UUID pending = outboxIdOf(api().openAccount(alice, "USD").id());

    int purged = housekeeping.purgePublishedBefore(clock.instant().plus(Duration.ofDays(1)));

    assertThat(purged).isPositive();
    assertThat(exists(published)).isFalse();
    assertThat(exists(pending)).isTrue();
    drain();
  }

  private void drain() {
    for (int i = 0; i < 1_000 && pendingCount() > 0; i++) {
      relay.relayBatch();
    }
    assertThat(pendingCount()).isZero();
  }

  private long pendingCount() {
    return jdbc.sql("SELECT count(*) FROM outbox_events WHERE published_at IS NULL")
        .query(Long.class)
        .single();
  }

  private UUID outboxIdOf(UUID aggregateId) {
    return jdbc.sql(
            "SELECT id FROM outbox_events WHERE aggregate_id = ? ORDER BY created_at LIMIT 1")
        .param(aggregateId)
        .query(UUID.class)
        .single();
  }

  private Instant publishedAt(UUID eventId) {
    return jdbc.sql("SELECT published_at FROM outbox_events WHERE id = ?")
        .param(eventId)
        .query(java.time.OffsetDateTime.class)
        .optional()
        .map(java.time.OffsetDateTime::toInstant)
        .orElse(null);
  }

  private boolean exists(UUID eventId) {
    return jdbc.sql("SELECT count(*) FROM outbox_events WHERE id = ?")
            .param(eventId)
            .query(Long.class)
            .single()
        == 1;
  }

  private ConsumerRecord<String, String> consumeUntilKey(String key) {
    Properties config = new Properties();
    config.put(
        ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, TestcontainersConfig.kafkaBootstrapServers());
    config.put(ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID());
    config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
    try (var consumer =
        new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
      consumer.subscribe(List.of(properties.topic()));
      Instant deadline = Instant.now().plusSeconds(30);
      while (Instant.now().isBefore(deadline)) {
        for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
          if (key.equals(record.key())) {
            return record;
          }
        }
      }
    }
    throw new AssertionError("No record with key " + key + " on " + properties.topic());
  }

  private static String header(ConsumerRecord<String, String> record, String name) {
    var header = record.headers().lastHeader(name);
    return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
  }
}
