package dev.guillen.ledger.adapters.out.id;

import dev.guillen.ledger.application.port.IdGenerator;
import dev.guillen.ledger.domain.UuidV7;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class UuidV7IdGenerator implements IdGenerator {

  private final Clock clock;
  private final SecureRandom random = new SecureRandom();

  public UuidV7IdGenerator(Clock clock) {
    this.clock = clock;
  }

  @Override
  public UUID next() {
    return UuidV7.from(clock.millis(), random);
  }
}
