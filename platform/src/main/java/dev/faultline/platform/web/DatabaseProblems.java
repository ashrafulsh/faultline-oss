package dev.faultline.platform.web;

import java.sql.SQLException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.UncategorizedDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class DatabaseProblems {

  private static final Logger LOG = LoggerFactory.getLogger(DatabaseProblems.class);
  private static final String LOCK_NOT_AVAILABLE = "55P03";

  @ExceptionHandler({
    DataAccessResourceFailureException.class,
    CannotCreateTransactionException.class,
    TransactionSystemException.class
  })
  ProblemDetail databaseUnavailable(Exception outage) {
    LOG.warn("the database cannot be reached: {}", outage.toString());
    return Problems.of(
        HttpStatus.SERVICE_UNAVAILABLE,
        "database-unavailable",
        "The database cannot be reached. Try again in a moment.");
  }

  @ExceptionHandler(UncategorizedDataAccessException.class)
  ProblemDetail somebodyElseWrites(UncategorizedDataAccessException waited) {
    if (!(waited.getCause() instanceof SQLException refused)
        || !LOCK_NOT_AVAILABLE.equals(refused.getSQLState())) {
      throw waited;
    }
    LOG.warn("a change waited too long for another one: {}", waited.toString());
    return Problems.of(
        HttpStatus.SERVICE_UNAVAILABLE,
        "busy",
        "Another change takes long. Nothing was changed; try again in a moment.");
  }
}
