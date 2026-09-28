package dev.guillen.ledger.config;

import dev.guillen.ledger.application.account.AccountService;
import dev.guillen.ledger.application.idempotency.IdempotencyService;
import dev.guillen.ledger.application.port.AccountRepository;
import dev.guillen.ledger.application.port.DomainEventOutbox;
import dev.guillen.ledger.application.port.IdGenerator;
import dev.guillen.ledger.application.port.IdempotencyRepository;
import dev.guillen.ledger.application.port.TransactionRunner;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the framework-free application services to their adapters. */
@Configuration(proxyBeanMethods = false)
class ApplicationConfig {

  @Bean
  IdempotencyService idempotencyService(IdempotencyRepository repository, Clock clock) {
    return new IdempotencyService(repository, clock);
  }

  @Bean
  AccountService accountService(
      AccountRepository accounts,
      IdempotencyService idempotency,
      TransactionRunner runner,
      IdGenerator ids,
      DomainEventOutbox outbox,
      Clock clock) {
    return new AccountService(accounts, idempotency, runner, ids, outbox, clock);
  }
}
