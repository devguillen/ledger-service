package dev.guillen.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.application.idempotency.ResourceType;
import dev.guillen.ledger.application.port.IdempotencyRepository;
import dev.guillen.ledger.application.port.TransactionRunner;
import dev.guillen.ledger.support.IntegrationTest;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class JdbcIdempotencyRepositoryIT extends IntegrationTest {

  @Autowired IdempotencyRepository repository;
  @Autowired TransactionRunner runner;
  @Autowired org.springframework.jdbc.core.simple.JdbcClient jdbc;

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

    int deleted = repository.deleteCreatedBefore(Instant.parse("2021-01-01T00:00:00Z"), 1_000);

    assertThat(deleted).isPositive();
    assertThat(repository.find(caller, "old")).isEmpty();
    assertThat(repository.find(caller, "new")).isPresent();
  }

  /** A purge removes one bounded batch per statement, oldest first, so it never times out. */
  @Test
  void purgeDeletesAtMostOneBatchOldestFirst() {
    Instant cutoff = Instant.parse("1991-01-01T00:00:00Z");
    repository.deleteCreatedBefore(cutoff, Integer.MAX_VALUE); // keys other tests left behind
    repository.tryInsert(caller, "oldest", fingerprint('d'), Instant.parse("1990-01-01T00:00:01Z"));
    repository.tryInsert(caller, "older", fingerprint('d'), Instant.parse("1990-01-01T00:00:02Z"));
    repository.tryInsert(caller, "old", fingerprint('d'), Instant.parse("1990-01-01T00:00:03Z"));

    assertThat(repository.deleteCreatedBefore(cutoff, 2)).isEqualTo(2);
    assertThat(repository.find(caller, "oldest")).isEmpty();
    assertThat(repository.find(caller, "older")).isEmpty();
    assertThat(repository.find(caller, "old")).isPresent();

    assertThat(repository.deleteCreatedBefore(cutoff, 2)).isEqualTo(1);
    assertThat(repository.find(caller, "old")).isEmpty();
  }

  /** Every replica runs the purge; overlapping runs must neither fail nor count a row twice. */
  @Test
  void concurrentPurgesShareTheWork() throws Exception {
    Instant cutoff = Instant.parse("1981-01-01T00:00:00Z");
    repository.deleteCreatedBefore(cutoff, Integer.MAX_VALUE); // keys other tests left behind
    for (int i = 0; i < 6; i++) {
      repository.tryInsert(
          caller,
          "ancient-" + i,
          fingerprint('e'),
          Instant.parse("1980-01-01T00:00:00Z").plusSeconds(i));
    }
    var start = new CountDownLatch(1);
    Callable<Integer> purge =
        () -> {
          start.await();
          int total = 0;
          int deleted;
          do {
            deleted = repository.deleteCreatedBefore(cutoff, 2);
            total += deleted;
          } while (deleted == 2);
          return total;
        };

    try (var pool = Executors.newFixedThreadPool(2)) {
      Future<Integer> first = pool.submit(purge);
      Future<Integer> second = pool.submit(purge);
      start.countDown();

      assertThat(first.get(30, TimeUnit.SECONDS) + second.get(30, TimeUnit.SECONDS)).isEqualTo(6);
    }
    for (int i = 0; i < 6; i++) {
      assertThat(repository.find(caller, "ancient-" + i)).isEmpty();
    }
  }

  /** A key another purge is deleting right now is skipped, not waited for. */
  @Test
  void aPurgeSkipsKeysThatAnotherPurgeHasLocked() throws Exception {
    Instant cutoff = Instant.parse("1971-01-01T00:00:00Z");
    repository.deleteCreatedBefore(cutoff, Integer.MAX_VALUE); // keys other tests left behind
    repository.tryInsert(caller, "busy", fingerprint('f'), Instant.parse("1970-01-01T00:00:01Z"));
    repository.tryInsert(caller, "free", fingerprint('f'), Instant.parse("1970-01-01T00:00:02Z"));
    var locked = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    CompletableFuture<Void> otherPurge =
        CompletableFuture.runAsync(
            () ->
                runner.inTransaction(
                    () -> {
                      jdbc.sql(
                              "SELECT 1 FROM idempotency_keys"
                                  + " WHERE caller_id = ? AND idempotency_key = 'busy' FOR UPDATE")
                          .param(caller)
                          .query(Integer.class)
                          .single();
                      locked.countDown();
                      await(release);
                      return null;
                    }));
    assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
    try {
      assertThat(repository.deleteCreatedBefore(cutoff, 10)).isEqualTo(1);
      assertThat(repository.find(caller, "free")).isEmpty();
      assertThat(repository.find(caller, "busy")).isPresent();
    } finally {
      release.countDown();
      otherPurge.get(10, TimeUnit.SECONDS);
      repository.deleteCreatedBefore(cutoff, 10);
    }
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
