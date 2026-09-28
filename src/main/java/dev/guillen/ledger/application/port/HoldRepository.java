package dev.guillen.ledger.application.port;

import dev.guillen.ledger.domain.hold.Hold;
import dev.guillen.ledger.domain.hold.HoldId;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface HoldRepository {

  void insert(Hold hold);

  void update(Hold hold);

  Optional<Hold> findById(HoldId id);

  /** Locks the hold for the rest of the current transaction. Holds are locked before accounts. */
  Optional<Hold> lockById(HoldId id);

  /**
   * Locks up to {@code limit} active holds whose deadline has passed, skipping holds another
   * transaction is already working on.
   */
  List<Hold> lockDueForExpiry(Instant now, int limit);
}
