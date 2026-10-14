package dev.guillen.ledger.adapters.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.guillen.ledger.support.IntegrationTest;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Reconciliation scans the whole ledger. It runs under its own statement timeout, not the request
 * path's 30 s, which a large ledger would exceed on every run.
 */
class JdbcReconciliationQueriesIT extends IntegrationTest {

  @Autowired JdbcClient jdbc;
  @Autowired PlatformTransactionManager transactions;

  @Test
  void checksRunUnderTheReconciliationTimeoutNotTheRequestTimeout() {
    var tight = new JdbcReconciliationQueries(jdbc, transactions, Duration.ofMillis(100));
    var generous = new JdbcReconciliationQueries(jdbc, transactions, Duration.ofSeconds(10));

    assertThatThrownBy(() -> tight.inCheck(sql -> sleep(sql, 0.5)))
        .isInstanceOf(DataAccessException.class)
        .hasMessageContaining("statement timeout");
    Long rows = generous.inCheck(sql -> sleep(sql, 0.5));
    assertThat(rows).isEqualTo(1L);
  }

  @Test
  void theTimeoutStaysInsideTheCheck() {
    var queries = new JdbcReconciliationQueries(jdbc, transactions, Duration.ofMillis(100));

    queries.inCheck(sql -> sleep(sql, 0));

    assertThat(jdbc.sql("SHOW statement_timeout").query(String.class).single())
        .as("the pool's own timeout, unchanged")
        .isEqualTo("30s");
  }

  private static long sleep(JdbcClient sql, double seconds) {
    return sql.sql("SELECT count(*) FROM (SELECT pg_sleep(?)) AS sleeping")
        .param(seconds)
        .query(Long.class)
        .single();
  }
}
