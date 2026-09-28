package dev.guillen.ledger.application.port;

import dev.guillen.ledger.domain.event.DomainEvent;

/** Records events in the current database transaction; a relay publishes them afterwards. */
public interface DomainEventOutbox {

  void append(DomainEvent event);
}
