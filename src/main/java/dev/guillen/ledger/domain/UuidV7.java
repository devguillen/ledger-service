package dev.guillen.ledger.domain;

import java.util.UUID;
import java.util.random.RandomGenerator;

/**
 * RFC 9562 version 7 UUIDs: 48 bits of Unix millis, a 12-bit {@code rand_a} field, then random
 * bits. Time-ordered ids keep B-tree inserts append-mostly and make ids sortable by creation time.
 */
public final class UuidV7 {

  /** The largest counter {@link #from(long, int, RandomGenerator)} can store in {@code rand_a}. */
  public static final int MAX_COUNTER = 0x0FFF;

  private UuidV7() {}

  /** An id whose {@code rand_a} is random as well. */
  public static UUID from(long epochMillis, RandomGenerator random) {
    return from(epochMillis, random.nextInt(MAX_COUNTER + 1), random);
  }

  /**
   * An id whose {@code rand_a} holds {@code counter}, so ids of the same millisecond sort by it
   * (RFC 9562, section 6.2, method 1). The remaining 62 bits stay random.
   */
  public static UUID from(long epochMillis, int counter, RandomGenerator random) {
    if (epochMillis < 0 || epochMillis >>> 48 != 0) {
      throw new IllegalArgumentException("epochMillis out of 48-bit range: " + epochMillis);
    }
    if (counter < 0 || counter > MAX_COUNTER) {
      throw new IllegalArgumentException("counter out of 12-bit range: " + counter);
    }
    long msb = (epochMillis << 16) | 0x7000L | counter;
    long lsb = (random.nextLong() & 0x3FFF_FFFF_FFFF_FFFFL) | 0x8000_0000_0000_0000L;
    return new UUID(msb, lsb);
  }
}
