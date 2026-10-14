package dev.guillen.ledger.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.domain.account.AccountId;
import dev.guillen.ledger.domain.hold.HoldId;
import dev.guillen.ledger.domain.transaction.TransactionId;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Ids print as their UUID: they end up in URLs, problem details and log lines. */
class IdsTest {

  private final UUID uuid = UUID.fromString("0192c0de-0000-7000-8000-000000000001");

  @Test
  void idsPrintAsTheirUuid() {
    assertThat(new AccountId(uuid)).hasToString(uuid.toString());
    assertThat(new HoldId(uuid)).hasToString(uuid.toString());
    assertThat(new TransactionId(uuid)).hasToString(uuid.toString());
  }
}
