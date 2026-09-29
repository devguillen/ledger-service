package dev.guillen.ledger.adapters.out.persistence;

import java.sql.SQLException;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.support.SQLExceptionSubclassTranslator;
import org.springframework.jdbc.support.SQLExceptionTranslator;
import org.springframework.stereotype.Component;

/**
 * Classifies the PostgreSQL errors that mean "try again" as transient, which Spring's default
 * translator leaves uncategorized. Everything else keeps Spring's default translation.
 */
@Component
class PostgresExceptionTranslator implements SQLExceptionTranslator {

  private static final String LOCK_NOT_AVAILABLE = "55P03"; // lock_timeout
  private static final String QUERY_CANCELED = "57014"; // statement_timeout
  private static final String DEADLOCK_DETECTED = "40P01";

  private final SQLExceptionTranslator fallback = new SQLExceptionSubclassTranslator();

  @Override
  public DataAccessException translate(String task, String sql, SQLException ex) {
    String state = ex.getSQLState();
    if (LOCK_NOT_AVAILABLE.equals(state) || DEADLOCK_DETECTED.equals(state)) {
      return new CannotAcquireLockException(task + ": " + ex.getMessage(), ex);
    }
    if (QUERY_CANCELED.equals(state)) {
      return new QueryTimeoutException(task + ": " + ex.getMessage(), ex);
    }
    return fallback.translate(task, sql, ex);
  }
}
