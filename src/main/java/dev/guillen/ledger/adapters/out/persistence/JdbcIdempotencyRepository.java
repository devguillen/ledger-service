package dev.guillen.ledger.adapters.out.persistence;

import static dev.guillen.ledger.adapters.out.persistence.SqlTypes.instant;
import static dev.guillen.ledger.adapters.out.persistence.SqlTypes.timestamp;
import static dev.guillen.ledger.adapters.out.persistence.SqlTypes.uuid;

import dev.guillen.ledger.application.idempotency.IdempotencyRecord;
import dev.guillen.ledger.application.idempotency.ResourceType;
import dev.guillen.ledger.application.port.IdempotencyRepository;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcIdempotencyRepository implements IdempotencyRepository {

  private final JdbcClient jdbc;

  JdbcIdempotencyRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public boolean tryInsert(String callerId, String key, String fingerprint, Instant now) {
    // ON CONFLICT waits for an in-flight claim on the same key to commit or roll back.
    return jdbc.sql(
                """
                INSERT INTO idempotency_keys (caller_id, idempotency_key, fingerprint, created_at)
                VALUES (:callerId, :key, :fingerprint, :createdAt)
                ON CONFLICT (caller_id, idempotency_key) DO NOTHING
                """)
            .param("callerId", callerId)
            .param("key", key)
            .param("fingerprint", fingerprint)
            .param("createdAt", timestamp(now))
            .update()
        == 1;
  }

  @Override
  public Optional<IdempotencyRecord> find(String callerId, String key) {
    return jdbc.sql(
            """
            SELECT caller_id, idempotency_key, fingerprint, resource_type, resource_id, created_at
            FROM idempotency_keys WHERE caller_id = :callerId AND idempotency_key = :key
            """)
        .param("callerId", callerId)
        .param("key", key)
        .query(
            (rs, row) -> {
              String type = rs.getString("resource_type");
              return new IdempotencyRecord(
                  rs.getString("caller_id"),
                  rs.getString("idempotency_key"),
                  rs.getString("fingerprint"),
                  type == null ? null : ResourceType.valueOf(type),
                  uuid(rs, "resource_id"),
                  instant(rs, "created_at"));
            })
        .optional();
  }

  @Override
  public void complete(String callerId, String key, ResourceType type, UUID resourceId) {
    jdbc.sql(
            """
            UPDATE idempotency_keys SET resource_type = :type, resource_id = :resourceId
            WHERE caller_id = :callerId AND idempotency_key = :key
            """)
        .param("type", type.name())
        .param("resourceId", resourceId)
        .param("callerId", callerId)
        .param("key", key)
        .update();
  }

  @Override
  public int deleteCreatedBefore(Instant cutoff, int limit) {
    return jdbc.sql(
            """
            DELETE FROM idempotency_keys k
            USING (SELECT caller_id, idempotency_key FROM idempotency_keys
                   WHERE created_at < :cutoff
                   ORDER BY created_at
                   LIMIT :limit
                   FOR UPDATE SKIP LOCKED) old
            WHERE k.caller_id = old.caller_id AND k.idempotency_key = old.idempotency_key
            """)
        .param("cutoff", timestamp(cutoff))
        .param("limit", limit)
        .update();
  }
}
