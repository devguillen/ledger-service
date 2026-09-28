package dev.guillen.ledger.adapters.out.id;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class UuidV7IdGeneratorTest {

  @Test
  void stampsIdsWithTheClockTime() {
    Instant at = Instant.parse("2026-03-01T10:15:30.123Z");
    var generator = new UuidV7IdGenerator(Clock.fixed(at, ZoneOffset.UTC));

    UUID id = generator.next();

    assertThat(id.version()).isEqualTo(7);
    assertThat(id.getMostSignificantBits() >>> 16).isEqualTo(at.toEpochMilli());
    assertThat(generator.next()).isNotEqualTo(id);
  }
}
