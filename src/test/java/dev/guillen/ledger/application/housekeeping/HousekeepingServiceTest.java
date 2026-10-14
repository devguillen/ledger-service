package dev.guillen.ledger.application.housekeeping;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import dev.guillen.ledger.application.idempotency.IdempotencyRecord;
import dev.guillen.ledger.application.idempotency.ResourceType;
import dev.guillen.ledger.application.port.IdempotencyRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class HousekeepingServiceTest {

  private static final Instant NOW = Instant.parse("2026-10-14T12:00:00Z");

  /** A backlog of expired keys is removed in bounded batches until a batch comes back short. */
  @Test
  void purgesExpiredKeysInBatchesUntilNoneAreLeft() {
    var keys = new ExpiredKeys(5);
    var housekeeping =
        new HousekeepingService(keys, Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofHours(24), 2);

    int purged = housekeeping.purgeExpiredIdempotencyKeys();

    assertThat(purged).isEqualTo(5);
    assertThat(keys.batches).containsExactly(2, 2, 1);
    assertThat(keys.cutoffs).containsOnly(NOW.minus(Duration.ofHours(24)));
  }

  @Test
  void anEmptyTableTakesOneShortBatch() {
    var keys = new ExpiredKeys(0);
    var housekeeping =
        new HousekeepingService(keys, Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofHours(24), 2);

    assertThat(housekeeping.purgeExpiredIdempotencyKeys()).isZero();
    assertThat(keys.batches).containsExactly(0);
  }

  @Test
  void aBatchSizeBelowOneIsRefused() {
    assertThatIllegalArgumentException()
        .isThrownBy(
            () ->
                new HousekeepingService(
                    new ExpiredKeys(0), Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofHours(24), 0));
  }

  /** Holds {@code remaining} expired keys and records each batch it was asked to delete. */
  private static final class ExpiredKeys implements IdempotencyRepository {

    final List<Integer> batches = new ArrayList<>();
    final List<Instant> cutoffs = new ArrayList<>();
    private int remaining;

    ExpiredKeys(int remaining) {
      this.remaining = remaining;
    }

    @Override
    public int deleteCreatedBefore(Instant cutoff, int limit) {
      int deleted = Math.min(limit, remaining);
      remaining -= deleted;
      batches.add(deleted);
      cutoffs.add(cutoff);
      return deleted;
    }

    @Override
    public boolean tryInsert(String callerId, String key, String fingerprint, Instant now) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Optional<IdempotencyRecord> find(String callerId, String key) {
      throw new UnsupportedOperationException();
    }

    @Override
    public void complete(String callerId, String key, ResourceType type, UUID resourceId) {
      throw new UnsupportedOperationException();
    }
  }
}
