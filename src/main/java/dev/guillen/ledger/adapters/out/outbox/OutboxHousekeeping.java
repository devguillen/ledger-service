package dev.guillen.ledger.adapters.out.outbox;

import java.time.Instant;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Keeps the outbox table small; unpublished events are never deleted. */
@Component
public class OutboxHousekeeping {

  private final JdbcClient jdbc;

  OutboxHousekeeping(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public int purgePublishedBefore(Instant cutoff) {
    return jdbc.sql("DELETE FROM outbox_events WHERE published_at < :cutoff")
        .param("cutoff", cutoff.atOffset(ZoneOffset.UTC))
        .update();
  }
}
