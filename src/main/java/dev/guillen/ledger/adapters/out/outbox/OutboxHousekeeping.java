package dev.guillen.ledger.adapters.out.outbox;

import java.time.Instant;
import java.time.ZoneOffset;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Keeps the outbox table small; unpublished events are never deleted. Deletes in bounded batches,
 * so a backlog that built up while the job was not running never outgrows one statement.
 */
@Component
public class OutboxHousekeeping {

  private final JdbcClient jdbc;
  private final int batchSize;

  OutboxHousekeeping(
      JdbcClient jdbc, @Value("${ledger.jobs.purge-batch-size:10000}") int batchSize) {
    if (batchSize < 1) {
      throw new IllegalArgumentException("The purge batch size must be at least 1: " + batchSize);
    }
    this.jdbc = jdbc;
    this.batchSize = batchSize;
  }

  public int purgePublishedBefore(Instant cutoff) {
    int total = 0;
    int deleted;
    do {
      deleted = purgeBatch(cutoff, batchSize);
      total += deleted;
    } while (deleted == batchSize);
    return total;
  }

  /**
   * Deletes at most {@code limit} events published before {@code cutoff}, oldest first; events
   * another purge is deleting at the same moment are skipped, not waited for.
   */
  int purgeBatch(Instant cutoff, int limit) {
    return jdbc.sql(
            """
            DELETE FROM outbox_events WHERE id IN (
              SELECT id FROM outbox_events
              WHERE published_at < :cutoff
              ORDER BY published_at
              LIMIT :limit
              FOR UPDATE SKIP LOCKED)
            """)
        .param("cutoff", cutoff.atOffset(ZoneOffset.UTC))
        .param("limit", limit)
        .update();
  }
}
