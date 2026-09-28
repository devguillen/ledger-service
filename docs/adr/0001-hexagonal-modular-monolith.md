# ADR-0001: Hexagonal modular monolith

- **Status:** Accepted
- **Date:** 2026-09-25

## Context

The ledger has one consistency boundary. A transfer must debit one account and credit another
atomically, and a hold capture must release a reservation and post a transaction in the same step.
Splitting accounts, transactions and holds into separate services would turn every money movement
into a distributed transaction (sagas and compensations) and would not add any capability the
product needs today.

We still want the properties that make services attractive: clear boundaries, business rules that
can be tested without infrastructure, and the freedom to replace technology at the edges.

## Decision

Ship one deployable service, structured as ports and adapters:

| Package | Contains | Depends on |
|---|---|---|
| `domain` | Money, accounts, transactions, holds, invariants, events | the JDK only |
| `application` | One service per use case, port interfaces, transaction boundaries through a `TransactionRunner` port | domain (+ SLF4J) |
| `adapters.in` | REST controllers, security, scheduling | application |
| `adapters.out` | JDBC repositories, outbox relay, metrics, id generation | application ports |
| `config` | Wiring of plain application classes as Spring beans | everything |

`ArchitectureTest` (ArchUnit) enforces these rules on every build:

- The domain imports nothing outside `java.*`.
- The application layer imports no framework code.
- Inbound and outbound adapters do not know each other.
- Outbound adapters do not depend on each other.
- An empty layer fails the build too.

## Consequences

- The domain and application code are plain Java. Property-based tests exercise the ledger rules
  in memory, thousands of times per build.
- The integration tests are the source of truth for wiring. They run the real HTTP stack,
  Postgres and Kafka through Testcontainers.
- Scaling is vertical plus horizontal replicas behind a load balancer. Every job is safe to run on
  every replica (see ADR-0002 and ADR-0005).
- If a part ever needs independent scaling, the ports are its seams. The outbox events are already
  the contract other services would consume.
