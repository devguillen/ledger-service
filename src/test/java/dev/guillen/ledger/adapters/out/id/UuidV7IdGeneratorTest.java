package dev.guillen.ledger.adapters.out.id;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class UuidV7IdGeneratorTest {

  private static final Instant AT = Instant.parse("2026-03-01T10:15:30.123Z");

  @Test
  void stampsIdsWithTheClockTime() {
    var generator = new UuidV7IdGenerator(Clock.fixed(AT, ZoneOffset.UTC));

    UUID id = generator.next();

    assertThat(id.version()).isEqualTo(7);
    assertThat(id.getMostSignificantBits() >>> 16).isEqualTo(AT.toEpochMilli());
    assertThat(generator.next()).isNotEqualTo(id);
  }

  /** Listings keyed by id return records in creation order, even within one millisecond. */
  @Test
  void idsStrictlyIncreaseWithinOneMillisecond() {
    var generator = new UuidV7IdGenerator(Clock.fixed(AT, ZoneOffset.UTC));

    // More ids than the 12-bit counter holds, so the generator must also roll over cleanly.
    List<String> ids = Stream.generate(generator::next).limit(10_000).map(UUID::toString).toList();

    assertThat(ids).isSorted().doesNotHaveDuplicates();
  }

  @Test
  void idsKeepIncreasingWhenTheClockStepsBack() {
    var clock = new SettableClock(AT);
    var generator = new UuidV7IdGenerator(clock);
    UUID before = generator.next();

    clock.set(AT.minusSeconds(1));
    UUID after = generator.next();

    assertThat(after.toString()).isGreaterThan(before.toString());
  }

  private static final class SettableClock extends Clock {

    private Instant now;

    SettableClock(Instant now) {
      this.now = now;
    }

    void set(Instant instant) {
      now = instant;
    }

    @Override
    public Instant instant() {
      return now;
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      throw new UnsupportedOperationException();
    }
  }
}
