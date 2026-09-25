package dev.guillen.ledger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class UuidV7Test {

  private final Random random = new Random(42);

  @Test
  void setsVersionSevenAndTheIetfVariant() {
    UUID id = UuidV7.from(1_700_000_000_000L, random);

    assertThat(id.version()).isEqualTo(7);
    assertThat(id.variant()).isEqualTo(2);
  }

  @Test
  void embedsTheUnixMillisInTheFirst48Bits() {
    long millis = 1_727_000_000_123L;

    UUID id = UuidV7.from(millis, random);

    assertThat(id.getMostSignificantBits() >>> 16).isEqualTo(millis);
    assertThat(id.toString()).startsWith("01921938-b67b-7"); // 1_727_000_000_123 = 0x01921938b67b
  }

  @Test
  void idsFromLaterMillisSortAfterEarlierOnesAsPostgresOrdersThem() {
    List<String> ids = new ArrayList<>();
    for (long millis = 1_700_000_000_000L; millis < 1_700_000_010_000L; millis++) {
      ids.add(UuidV7.from(millis, random).toString());
    }

    assertThat(ids).isSorted();
  }

  @Test
  void rejectsTimestampsThatDoNotFitIn48Bits() {
    assertThatIllegalArgumentException().isThrownBy(() -> UuidV7.from(-1, random));
    assertThatIllegalArgumentException().isThrownBy(() -> UuidV7.from(1L << 48, random));
  }

  @Test
  void idsWithinTheSameMillisecondAreDistinct() {
    var seen = new HashSet<UUID>();
    for (int i = 0; i < 10_000; i++) {
      seen.add(UuidV7.from(1_700_000_000_000L, random));
    }

    assertThat(seen).hasSize(10_000);
  }
}
