package dev.guillen.ledger.application.idempotency;

import static dev.guillen.ledger.domain.DomainAssertions.assertRejected;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import dev.guillen.ledger.application.port.IdempotencyRepository;
import dev.guillen.ledger.domain.ErrorCode;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class IdempotencyServiceTest {

  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

  private final InMemoryIdempotencyRepository repository = new InMemoryIdempotencyRepository();
  private final IdempotencyService service =
      new IdempotencyService(repository, Clock.fixed(NOW, ZoneOffset.UTC));
  private final AtomicInteger executions = new AtomicInteger();
  private final AtomicInteger loads = new AtomicInteger();
  private final UUID createdId = UUID.randomUUID();

  @Test
  void firstRequestExecutesAndRecordsTheCreatedResource() {
    IdempotentResult<String> result = execute(request("alice", "k1", "fp-1"), ResourceType.ACCOUNT);

    assertThat(executions).hasValue(1);
    assertThat(result.replayed()).isFalse();
    assertThat(result.value()).isEqualTo("created " + createdId);
    assertThat(loads).as("a fresh result is returned as built, not re-read").hasValue(0);
    assertThat(repository.find("alice", "k1"))
        .get()
        .satisfies(
            record -> {
              assertThat(record.fingerprint()).isEqualTo("fp-1");
              assertThat(record.resourceType()).isEqualTo(ResourceType.ACCOUNT);
              assertThat(record.resourceId()).isEqualTo(createdId);
              assertThat(record.createdAt()).isEqualTo(NOW);
            });
  }

  @Test
  void repeatedRequestReplaysWithoutExecutingAgain() {
    execute(request("alice", "k1", "fp-1"), ResourceType.ACCOUNT);

    IdempotentResult<String> replay = execute(request("alice", "k1", "fp-1"), ResourceType.ACCOUNT);

    assertThat(executions).hasValue(1);
    assertThat(replay.replayed()).isTrue();
    assertThat(replay.value()).isEqualTo("loaded " + createdId);
    assertThat(loads).hasValue(1);
  }

  @Test
  void reusingAKeyForADifferentRequestIsRejected() {
    execute(request("alice", "k1", "fp-1"), ResourceType.ACCOUNT);

    assertRejected(
        () -> execute(request("alice", "k1", "fp-2"), ResourceType.ACCOUNT),
        ErrorCode.IDEMPOTENCY_KEY_REUSED);
    assertThat(executions).hasValue(1);
  }

  @Test
  void reusingAKeyForADifferentKindOfResourceIsRejected() {
    execute(request("alice", "k1", "fp-1"), ResourceType.ACCOUNT);

    assertRejected(
        () -> execute(request("alice", "k1", "fp-1"), ResourceType.TRANSACTION),
        ErrorCode.IDEMPOTENCY_KEY_REUSED);
  }

  @Test
  void keysAreScopedPerCaller() {
    execute(request("alice", "k1", "fp-1"), ResourceType.ACCOUNT);

    IdempotentResult<String> bob = execute(request("bob", "k1", "fp-1"), ResourceType.ACCOUNT);

    assertThat(bob.replayed()).isFalse();
    assertThat(executions).hasValue(2);
  }

  @Test
  void aKeyWithoutARecordedResourceIsAnInvariantViolation() {
    repository.tryInsert("alice", "k1", "fp-1", NOW);

    assertThatIllegalStateException()
        .isThrownBy(() -> execute(request("alice", "k1", "fp-1"), ResourceType.ACCOUNT));
  }

  private IdempotentResult<String> execute(IdempotencyRequest request, ResourceType type) {
    return service.execute(
        request,
        type,
        () -> {
          executions.incrementAndGet();
          return "created " + createdId;
        },
        created -> createdId,
        id -> {
          loads.incrementAndGet();
          return "loaded " + id;
        });
  }

  private static IdempotencyRequest request(String caller, String key, String fingerprint) {
    return new IdempotencyRequest(caller, key, fingerprint);
  }

  /** Non-transactional stand-in; rollback semantics are covered by the integration tests. */
  private static final class InMemoryIdempotencyRepository implements IdempotencyRepository {

    private final Map<String, IdempotencyRecord> records = new HashMap<>();

    @Override
    public boolean tryInsert(String callerId, String key, String fingerprint, Instant now) {
      return records.putIfAbsent(
              callerId + "/" + key,
              new IdempotencyRecord(callerId, key, fingerprint, null, null, now))
          == null;
    }

    @Override
    public Optional<IdempotencyRecord> find(String callerId, String key) {
      return Optional.ofNullable(records.get(callerId + "/" + key));
    }

    @Override
    public void complete(String callerId, String key, ResourceType type, UUID resourceId) {
      records.computeIfPresent(
          callerId + "/" + key,
          (k, r) ->
              new IdempotencyRecord(
                  r.callerId(), r.key(), r.fingerprint(), type, resourceId, r.createdAt()));
    }

    @Override
    public int deleteCreatedBefore(Instant cutoff) {
      int before = records.size();
      records.values().removeIf(r -> r.createdAt().isBefore(cutoff));
      return before - records.size();
    }
  }
}
