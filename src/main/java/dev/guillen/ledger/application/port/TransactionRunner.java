package dev.guillen.ledger.application.port;

import java.util.function.Supplier;

/**
 * Runs work in a single database transaction: committed if it returns, rolled back if it throws.
 */
public interface TransactionRunner {

  <T> T inTransaction(Supplier<T> work);
}
