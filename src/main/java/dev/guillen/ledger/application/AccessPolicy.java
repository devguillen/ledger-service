package dev.guillen.ledger.application;

import dev.guillen.ledger.domain.ErrorCode;
import dev.guillen.ledger.domain.LedgerException;
import dev.guillen.ledger.domain.account.Account;

/**
 * Ownership rules. A customer touching someone else's account gets "not found" rather than
 * "forbidden", so account ids cannot be probed for existence.
 */
public final class AccessPolicy {

  private AccessPolicy() {}

  public static void requireAccountAccess(Caller caller, Account account) {
    if (!caller.operator() && !account.isOwnedBy(caller.subject())) {
      throw accountNotFound(account.id().toString());
    }
  }

  public static LedgerException accountNotFound(String accountId) {
    return new LedgerException(ErrorCode.ACCOUNT_NOT_FOUND, "Account " + accountId + " not found");
  }
}
