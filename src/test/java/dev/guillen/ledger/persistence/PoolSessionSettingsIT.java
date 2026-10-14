package dev.guillen.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.support.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The limits every pooled connection runs under (application.yml). */
class PoolSessionSettingsIT extends IntegrationTest {

  @Autowired JdbcClient jdbc;

  @Test
  void requestsWaitBrieflyForLocksAndRunBoundedStatements() {
    assertThat(setting("lock_timeout")).isEqualTo("3s");
    assertThat(setting("statement_timeout")).isEqualTo("30s");
  }

  /**
   * A session whose client vanished mid-transaction (a node that died, a network partition) would
   * keep its locks, including the relay's advisory lock, until TCP keepalive notices: hours.
   */
  @Test
  void aTransactionLeftIdleIsEndedAfterAMinute() {
    assertThat(setting("idle_in_transaction_session_timeout")).isEqualTo("1min");
  }

  private String setting(String name) {
    return jdbc.sql("SHOW " + name).query(String.class).single();
  }
}
