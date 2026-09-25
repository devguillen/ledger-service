package dev.guillen.ledger.domain.account;

public enum AccountType {
  /** A customer wallet: a liability of the platform, never below zero available funds. */
  CUSTOMER,
  /** Internal bookkeeping (e.g. settlement); may go negative. */
  SYSTEM
}
