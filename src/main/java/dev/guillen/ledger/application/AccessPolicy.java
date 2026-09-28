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

  /**
   * Operators see everything; anyone else sees only customer accounts they own. The type check
   * matters: system accounts have a reserved owner id that a token subject could collide with.
   */
  public static boolean canAccess(Caller caller, Account account) {
    return caller.operator() || (account.isCustomer() && account.isOwnedBy(caller.subject()));
  }

  public static void requireAccountAccess(Caller caller, Account account) {
    if (!canAccess(caller, account)) {
      throw accountNotFound(account.id().toString());
    }
  }

  public static LedgerException accountNotFound(String accountId) {
    return new LedgerException(ErrorCode.ACCOUNT_NOT_FOUND, "Account " + accountId + " not found");
  }
}
