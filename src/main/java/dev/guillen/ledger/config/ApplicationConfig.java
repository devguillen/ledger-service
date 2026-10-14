package dev.guillen.ledger.config;

import dev.guillen.ledger.application.account.AccountService;
import dev.guillen.ledger.application.hold.HoldService;
import dev.guillen.ledger.application.housekeeping.HousekeepingService;
import dev.guillen.ledger.application.idempotency.IdempotencyService;
import dev.guillen.ledger.application.movement.MovementService;
import dev.guillen.ledger.application.port.AccountRepository;
import dev.guillen.ledger.application.port.DomainEventOutbox;
import dev.guillen.ledger.application.port.HoldRepository;
import dev.guillen.ledger.application.port.IdGenerator;
import dev.guillen.ledger.application.port.IdempotencyRepository;
import dev.guillen.ledger.application.port.JobRuns;
import dev.guillen.ledger.application.port.LedgerMetrics;
import dev.guillen.ledger.application.port.ReconciliationQueries;
import dev.guillen.ledger.application.port.TransactionRepository;
import dev.guillen.ledger.application.port.TransactionRunner;
import dev.guillen.ledger.application.posting.PostingService;
import dev.guillen.ledger.application.reconciliation.ReconciliationService;
import dev.guillen.ledger.application.transaction.TransactionService;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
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
      TransactionRepository transactions,
      IdempotencyService idempotency,
      TransactionRunner runner,
      IdGenerator ids,
      DomainEventOutbox outbox,
      Clock clock) {
    return new AccountService(accounts, transactions, idempotency, runner, ids, outbox, clock);
  }

  @Bean
  PostingService postingService(
      AccountRepository accounts, TransactionRepository transactions, DomainEventOutbox outbox) {
    return new PostingService(accounts, transactions, outbox);
  }

  @Bean
  MovementService movementService(
      AccountRepository accounts,
      TransactionRepository transactions,
      PostingService posting,
      IdempotencyService idempotency,
      TransactionRunner runner,
      IdGenerator ids,
      LedgerMetrics metrics,
      Clock clock) {
    return new MovementService(
        accounts, transactions, posting, idempotency, runner, ids, metrics, clock);
  }

  @Bean
  TransactionService transactionService(
      AccountRepository accounts,
      TransactionRepository transactions,
      PostingService posting,
      IdempotencyService idempotency,
      TransactionRunner runner,
      IdGenerator ids,
      LedgerMetrics metrics,
      Clock clock) {
    return new TransactionService(
        accounts, transactions, posting, idempotency, runner, ids, metrics, clock);
  }

  @Bean
  HoldService holdService(
      AccountRepository accounts,
      HoldRepository holds,
      PostingService posting,
      IdempotencyService idempotency,
      TransactionRunner runner,
      IdGenerator ids,
      DomainEventOutbox outbox,
      LedgerMetrics metrics,
      Clock clock) {
    return new HoldService(
        accounts, holds, posting, idempotency, runner, ids, outbox, metrics, clock);
  }

  /**
   * A run that has not finished is presumed dead after its four checks could each have used their
   * whole timeout, plus one interval.
   */
  @Bean
  ReconciliationService reconciliationService(
      ReconciliationQueries queries,
      LedgerMetrics metrics,
      JobRuns runs,
      Clock clock,
      @Value("${ledger.jobs.reconciliation-interval:5m}") Duration every,
      @Value("${ledger.jobs.reconciliation-timeout:10m}") Duration checkTimeout) {
    return new ReconciliationService(
        queries, metrics, runs, clock, every, checkTimeout.multipliedBy(4).plus(every));
  }

  @Bean
  HousekeepingService housekeepingService(
      IdempotencyRepository idempotencyKeys,
      Clock clock,
      @Value("${ledger.jobs.idempotency-retention:24h}") Duration idempotencyRetention,
      @Value("${ledger.jobs.purge-batch-size:10000}") int purgeBatchSize) {
    return new HousekeepingService(idempotencyKeys, clock, idempotencyRetention, purgeBatchSize);
  }
}
