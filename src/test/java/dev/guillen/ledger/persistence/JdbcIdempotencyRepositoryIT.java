package dev.guillen.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.application.idempotency.ResourceType;
import dev.guillen.ledger.application.port.IdempotencyRepository;
import dev.guillen.ledger.application.port.TransactionRunner;
import dev.guillen.ledger.support.IntegrationTest;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class JdbcIdempotencyRepositoryIT extends IntegrationTest {

  @Autowired IdempotencyRepository repository;
  @Autowired TransactionRunner runner;

  private final String caller = "caller-" + UUID.randomUUID();
  private final Instant now = Instant.parse("2026-06-01T10:00:00Z");

  @Test
  void aKeyCanBeClaimedOncePerCaller() {
    assertThat(repository.tryInsert(caller, "k1", fingerprint('a'), now)).isTrue();
    assertThat(repository.tryInsert(caller, "k1", fingerprint('a'), now)).isFalse();
    assertThat(repository.tryInsert("other-" + caller, "k1", fingerprint('a'), now)).isTrue();
  }

  @Test
  void completingAKeyRecordsTheResource() {
    UUID resource = UUID.randomUUID();
    repository.tryInsert(caller, "k1", fingerprint('b'), now);

    repository.complete(caller, "k1", ResourceType.HOLD, resource);

    assertThat(repository.find(caller, "k1"))
        .get()
        .satisfies(
            record -> {
              assertThat(record.fingerprint()).isEqualTo(fingerprint('b'));
              assertThat(record.resourceType()).isEqualTo(ResourceType.HOLD);
              assertThat(record.resourceId()).isEqualTo(resource);
              assertThat(record.createdAt()).isEqualTo(now);
            });
    assertThat(repository.find(caller, "missing")).isEmpty();
  }

  @Test
  void purgeRemovesOnlyKeysOlderThanTheCutoff() {
    repository.tryInsert(caller, "old", fingerprint('c'), Instant.parse("2020-01-01T00:00:00Z"));
    repository.tryInsert(caller, "new", fingerprint('c'), Instant.parse("2099-01-01T00:00:00Z"));

    int deleted = repository.deleteCreatedBefore(Instant.parse("2021-01-01T00:00:00Z"));

    assertThat(deleted).isPositive();
    assertThat(repository.find(caller, "old")).isEmpty();
    assertThat(repository.find(caller, "new")).isPresent();
  }

  @Test
  void aConcurrentClaimWaitsForTheFirstToCommitAndThenLoses() throws Exception {
    var firstClaimed = new CountDownLatch(1);
    var releaseFirst = new CountDownLatch(1);
    UUID resource = UUID.randomUUID();

    CompletableFuture<Void> first =
        CompletableFuture.runAsync(
            () ->
                runner.inTransaction(
                    () -> {
                      repository.tryInsert(caller, "race", fingerprint('d'), now);
                      firstClaimed.countDown();
                      await(releaseFirst);
                      repository.complete(caller, "race", ResourceType.TRANSACTION, resource);
                      return null;
                    }));
    assertThat(firstClaimed.await(10, TimeUnit.SECONDS)).isTrue();

    CompletableFuture<Boolean> second =
        CompletableFuture.supplyAsync(
            () ->
                runner.inTransaction(
                    () -> repository.tryInsert(caller, "race", fingerprint('d'), now)));
    Thread.sleep(Duration.ofMillis(300));
    assertThat(second).as("second claim must block while the first is in flight").isNotDone();

    releaseFirst.countDown();
    first.get(10, TimeUnit.SECONDS);

    assertThat(second.get(10, TimeUnit.SECONDS)).isFalse();
    assertThat(repository.find(caller, "race").orElseThrow().resourceId()).isEqualTo(resource);
  }

  private static String fingerprint(char c) {
    return String.valueOf(c).repeat(64);
  }

  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(10, TimeUnit.SECONDS)) {
        throw new IllegalStateException("timed out");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }
}
