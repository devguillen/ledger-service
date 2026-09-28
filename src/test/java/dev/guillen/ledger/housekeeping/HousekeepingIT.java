package dev.guillen.ledger.housekeeping;

import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.application.housekeeping.HousekeepingService;
import dev.guillen.ledger.application.port.IdempotencyRepository;
import dev.guillen.ledger.support.IntegrationTest;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class HousekeepingIT extends IntegrationTest {

  @Autowired HousekeepingService housekeeping;
  @Autowired IdempotencyRepository keys;
  @Autowired Clock clock;

  @Test
  void idempotencyKeysAreKeptForTheRetentionPeriodThenPurged() {
    String caller = "caller-" + UUID.randomUUID();
    keys.tryInsert(caller, "old", "a".repeat(64), clock.instant().minus(Duration.ofHours(25)));
    keys.tryInsert(caller, "recent", "a".repeat(64), clock.instant().minus(Duration.ofHours(23)));

    int purged = housekeeping.purgeExpiredIdempotencyKeys();

    assertThat(purged).isPositive();
    assertThat(keys.find(caller, "old")).isEmpty();
    assertThat(keys.find(caller, "recent")).isPresent();
  }
}
