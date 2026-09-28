package dev.guillen.ledger.application.port;

import dev.guillen.ledger.domain.account.Account;
import dev.guillen.ledger.domain.account.AccountId;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface AccountRepository {

  void insert(Account account);

  Optional<Account> findById(AccountId id);

  List<Account> findAllByIds(Collection<AccountId> ids);

  /** The owner's accounts, oldest first. */
  List<Account> findByOwner(String ownerId);

  /**
   * Locks the given accounts for the rest of the current transaction, always in ascending id order
   * so concurrent callers cannot deadlock. Unknown ids are simply absent from the result.
   */
  Map<AccountId, Account> lockAll(Collection<AccountId> ids);

  /** Persists balance and held amount of accounts previously obtained from {@link #lockAll}. */
  void saveBalances(Collection<Account> accounts);
}
