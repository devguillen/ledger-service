package dev.guillen.ledger.adapters.out.id;

import dev.guillen.ledger.application.port.IdGenerator;
import dev.guillen.ledger.domain.UuidV7;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Version 7 UUIDs that strictly increase within this process, so listings keyed by id return
 * records in creation order. Inside one millisecond a counter in {@code rand_a} orders the ids (RFC
 * 9562, section 6.2, method 1). Across replicas the order is only as exact as their clocks agree.
 */
@Component
public class UuidV7IdGenerator implements IdGenerator {

  /** Each millisecond's counter starts below half its range: room for at least 2048 more ids. */
  private static final int COUNTER_SEED_BOUND = (UuidV7.MAX_COUNTER + 1) / 2;

  private final Clock clock;
  private final SecureRandom random = new SecureRandom();
  private long lastMillis = -1;
  private int counter;

  public UuidV7IdGenerator(Clock clock) {
    this.clock = clock;
  }

  @Override
  public synchronized UUID next() {
    long now = clock.millis();
    if (now > lastMillis) {
      lastMillis = now;
      counter = random.nextInt(COUNTER_SEED_BOUND);
    } else if (counter < UuidV7.MAX_COUNTER) {
      // Same millisecond, or the clock stepped back: keep the last timestamp and count up.
      counter++;
    } else {
      // Counter exhausted: borrow the next millisecond rather than repeat or reorder an id.
      lastMillis++;
      counter = random.nextInt(COUNTER_SEED_BOUND);
    }
    return UuidV7.from(lastMillis, counter, random);
  }
}
