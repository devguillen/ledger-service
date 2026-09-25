package dev.guillen.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.support.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

class SmokeIT extends IntegrationTest {

  @Autowired JdbcClient jdbc;

  @Test
  void contextStartsAgainstRealPostgres() {
    assertThat(jdbc.sql("select 1").query(Integer.class).single()).isEqualTo(1);
  }
}
