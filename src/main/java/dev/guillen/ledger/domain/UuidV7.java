package dev.guillen.ledger.domain;

import java.util.UUID;
import java.util.random.RandomGenerator;

/**
 * RFC 9562 version 7 UUIDs: 48 bits of Unix millis followed by random bits. Time-ordered ids keep
 * B-tree inserts append-mostly and make ids sortable by creation time.
 */
public final class UuidV7 {

  private UuidV7() {}

  public static UUID from(long epochMillis, RandomGenerator random) {
    if (epochMillis < 0 || epochMillis >>> 48 != 0) {
      throw new IllegalArgumentException("epochMillis out of 48-bit range: " + epochMillis);
    }
    long randA = random.nextLong() & 0x0FFFL;
    long msb = (epochMillis << 16) | 0x7000L | randA;
    long lsb = (random.nextLong() & 0x3FFF_FFFF_FFFF_FFFFL) | 0x8000_0000_0000_0000L;
    return new UUID(msb, lsb);
  }
}
