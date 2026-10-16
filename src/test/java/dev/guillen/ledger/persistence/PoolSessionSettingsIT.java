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

  /**
   * Without a transaction open, a vanished client's session would linger, and one blocked writing
   * to it would stay "active", until the operating system gives up: hours. PostgreSQL's own
   * keepalive probes and user timeout notice within about a minute.
   */
  @Test
  void aSessionWhoseClientVanishedIsNoticedWithinAboutAMinute() {
    assertThat(setting("tcp_keepalives_idle")).isEqualTo("30");
    assertThat(setting("tcp_keepalives_interval")).isEqualTo("10");
    assertThat(setting("tcp_keepalives_count")).isEqualTo("3");
    assertThat(setting("tcp_user_timeout")).isEqualTo("60000"); // ms
  }

  private String setting(String name) {
    return jdbc.sql("SHOW " + name).query(String.class).single();
  }
}
