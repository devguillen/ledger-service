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
  @Autowired OutboxBacklog backlog;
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
    assertThat(envelope.get("schemaVersion").asInt()).isEqualTo(1);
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
            backlog,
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
  void aLateFailureHoldsBackOnlyThatAggregateWhileOthersKeepFlowing() {
    drain();
    UUID a = UUID.randomUUID();
    UUID b = UUID.randomUUID();
    UUID c = UUID.randomUUID();
    UUID a1 = pendingEvent(a, 1);
    UUID b1 = pendingEvent(b, 2);
    UUID a2 = pendingEvent(a, 3);
    UUID c1 = pendingEvent(c, 4);
    var sender = new ScriptedSender().failLater(a);

    int published = relayWith(sender).relayBatch();

    assertThat(published).isEqualTo(2);
    assertThat(publishedAt(b1)).isNotNull();
    assertThat(publishedAt(c1)).isNotNull();
    assertThat(publishedAt(a1)).as("the failed event is retried later").isNull();
    assertThat(publishedAt(a2)).as("held back so it cannot overtake a1").isNull();
    assertThat(attempts(a1)).isEqualTo(1);
    assertThat(lastError(a1)).contains("partition unavailable");
    drain();
  }

  @Test
  void eventsLeaveInCreationOrderEvenWithinTheSameMillisecond() {
    drain();
    UUID hold = UUID.randomUUID();
    Instant sameMillisecond = clock.instant();
    // Ids deliberately sort the other way round: ordering must not depend on them.
    UUID authorized =
        pendingEvent(
            UUID.fromString("ffffffff-ffff-7fff-bfff-ffffffffffff"), hold, sameMillisecond);
    UUID captured =
        pendingEvent(
            UUID.fromString("00000000-0000-7000-8000-000000000001"), hold, sameMillisecond);
    var sender = new ScriptedSender();

    relayWith(sender).relayBatch();

    assertThat(sender.sentEventIds).containsExactly(authorized.toString(), captured.toString());
  }

  /** Every replica, publishing or not, sees how long the head of the queue has waited. */
  @Test
  void theAgeOfTheOldestPendingEventIsExported() {
    drain();
    pendingEvent(UUID.randomUUID(), UUID.randomUUID(), clock.instant().minusSeconds(600));
    var broken =
        relayWith(
            record ->
                java.util.concurrent.CompletableFuture.failedFuture(
                    new IllegalStateException("broker unavailable")));

    broken.relayBatch();

    assertThat(meters.get("ledger.outbox.oldest.age").gauge().value()).isGreaterThanOrEqualTo(600);
    drain();
  }

  @Test
  void housekeepingRefusesABatchSizeBelowOne() {
    org.assertj.core.api.Assertions.assertThatIllegalArgumentException()
        .isThrownBy(() -> new OutboxHousekeeping(jdbc, 0));
  }

  /** Events written before the sequence existed have no seq; they are the oldest and go first. */
  @Test
  void eventsWithoutASequenceNumberLeaveFirstInCreationOrder() {
    drain();
    UUID aggregate = UUID.randomUUID();
    Instant base = clock.instant();
    UUID newest = pendingEvent(UUID.randomUUID(), aggregate, base.plusMillis(3));
    UUID unnumberedSecond = pendingEvent(UUID.randomUUID(), aggregate, base.plusMillis(2));
    UUID unnumberedFirst = pendingEvent(UUID.randomUUID(), aggregate, base.plusMillis(1));
    jdbc.sql("UPDATE outbox_events SET seq = NULL WHERE id IN (?, ?)")
        .params(unnumberedFirst, unnumberedSecond)
        .update();
    var sender = new ScriptedSender();

    relayWith(sender).relayBatch();

    assertThat(sender.sentEventIds)
        .containsExactly(
            unnumberedFirst.toString(), unnumberedSecond.toString(), newest.toString());
  }

  /**
   * With several replicas, a second relay must not publish while the first is mid-batch: it could
   * send an aggregate's later event before the earlier one that the first relay still holds.
   */
  @Test
  void aSecondRelayStandsDownWhileAnotherIsPublishing() throws Exception {
    drain();
    UUID aggregate = UUID.randomUUID();
    UUID first = pendingEvent(aggregate, 1);
    UUID second = pendingEvent(aggregate, 2);
    var firstRelayIsSending = new java.util.concurrent.CountDownLatch(1);
    var letFirstRelayFinish = new java.util.concurrent.CountDownLatch(1);
    var sender = new ScriptedSender();
    EventSender slowSender =
        record -> {
          firstRelayIsSending.countDown();
          try {
            letFirstRelayFinish.await(10, java.util.concurrent.TimeUnit.SECONDS);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          return sender.send(record);
        };
    // The first relay's batch holds only the first event, so the second event is free to claim.
    var oneAtATime =
        new OutboxProperties(
            properties.topic(),
            properties.partitions(),
            properties.replicas(),
            1,
            properties.sendTimeout(),
            properties.retention(),
            properties.pollInterval());
    var firstRelay =
        new OutboxRelay(jdbc, transactions, slowSender, oneAtATime, json, backlog, clock);
    var secondRelay = relayWith(sender);

    var firstRun = java.util.concurrent.CompletableFuture.supplyAsync(firstRelay::relayBatch);
    assertThat(firstRelayIsSending.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
    int publishedMeanwhile = secondRelay.relayBatch();
    letFirstRelayFinish.countDown();

    assertThat(publishedMeanwhile).isZero();
    assertThat(firstRun.get(10, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(1);
    assertThat(secondRelay.relayBatch()).isEqualTo(1);
    assertThat(sender.sentEventIds).containsExactly(first.toString(), second.toString());
  }

  @Test
  void aSynchronousSendFailureStopsIssuingFurtherSends() {
    drain();
    UUID x = UUID.randomUUID();
    UUID x1 = pendingEvent(x, 1);
    pendingEvent(UUID.randomUUID(), 2);
    pendingEvent(UUID.randomUUID(), 3);
    var sender = new ScriptedSender().throwOnSend(x);

    int published = relayWith(sender).relayBatch();

    assertThat(published).isZero();
    assertThat(sender.sentKeys)
        .as("no sends after the one that failed synchronously")
        .containsExactly(x.toString());
    assertThat(attempts(x1)).isEqualTo(1);
    assertThat(lastError(x1)).contains("metadata unavailable");
    drain();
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

  /** Like the idempotency purge: bounded batches, so a backlog never outgrows one statement. */
  @Test
  void housekeepingPurgesInBatches() {
    drain();
    Instant longAgo = Instant.parse("1990-01-01T00:00:00Z");
    List<UUID> old = new java.util.ArrayList<>();
    for (int i = 0; i < 5; i++) {
      UUID event = pendingEvent(UUID.randomUUID(), i);
      jdbc.sql("UPDATE outbox_events SET published_at = ? WHERE id = ?")
          .params(
              java.time.OffsetDateTime.ofInstant(longAgo.plusSeconds(i), java.time.ZoneOffset.UTC),
              event)
          .update();
      old.add(event);
    }
    var housekeeping = new OutboxHousekeeping(jdbc, 2);
    Instant cutoff = Instant.parse("1991-01-01T00:00:00Z");

    assertThat(housekeeping.purgeBatch(cutoff, 2)).isEqualTo(2);
    assertThat(exists(old.get(0))).as("oldest first").isFalse();
    assertThat(exists(old.get(4))).isTrue();

    assertThat(housekeeping.purgePublishedBefore(cutoff)).isEqualTo(3);
    assertThat(old).noneMatch(this::exists);
  }

  /** Sends succeed unless scripted otherwise for a record key (the aggregate id). */
  private static final class ScriptedSender implements EventSender {

    final List<String> sentKeys = new java.util.concurrent.CopyOnWriteArrayList<>();
    final List<String> sentEventIds = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final java.util.Set<String> failLater = new java.util.HashSet<>();
    private final java.util.Set<String> throwOnSend = new java.util.HashSet<>();

    ScriptedSender failLater(UUID key) {
      failLater.add(key.toString());
      return this;
    }

    ScriptedSender throwOnSend(UUID key) {
      throwOnSend.add(key.toString());
      return this;
    }

    @Override
    public java.util.concurrent.CompletableFuture<?> send(
        org.apache.kafka.clients.producer.ProducerRecord<String, String> record) {
      sentKeys.add(record.key());
      sentEventIds.add(
          new String(record.headers().lastHeader("event-id").value(), StandardCharsets.UTF_8));
      if (throwOnSend.contains(record.key())) {
        throw new IllegalStateException("metadata unavailable");
      }
      if (failLater.contains(record.key())) {
        return java.util.concurrent.CompletableFuture.supplyAsync(
            () -> {
              throw new IllegalStateException("partition unavailable");
            },
            java.util.concurrent.CompletableFuture.delayedExecutor(
                50, java.util.concurrent.TimeUnit.MILLISECONDS));
      }
      return java.util.concurrent.CompletableFuture.completedFuture(null);
    }
  }

  private OutboxRelay relayWith(EventSender sender) {
    return new OutboxRelay(jdbc, transactions, sender, properties, json, backlog, clock);
  }

  /**
   * An unpublished event for {@code aggregateId}; {@code order} fixes its position in the queue.
   */
  private UUID pendingEvent(UUID aggregateId, int order) {
    return pendingEvent(UUID.randomUUID(), aggregateId, clock.instant().plusMillis(order));
  }

  private UUID pendingEvent(UUID id, UUID aggregateId, Instant createdAt) {
    jdbc.sql(
            "INSERT INTO outbox_events (id, aggregate_type, aggregate_id, event_type, payload, created_at) "
                + "VALUES (?, 'TEST', ?, 'TestEvent', '{}'::jsonb, ?)")
        .params(
            id,
            aggregateId,
            java.time.OffsetDateTime.ofInstant(createdAt, java.time.ZoneOffset.UTC))
        .update();
    return id;
  }

  private int attempts(UUID eventId) {
    return jdbc.sql("SELECT attempts FROM outbox_events WHERE id = ?")
        .param(eventId)
        .query(Integer.class)
        .single();
  }

  private String lastError(UUID eventId) {
    return jdbc.sql("SELECT last_error FROM outbox_events WHERE id = ?")
        .param(eventId)
        .query(String.class)
        .single();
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
