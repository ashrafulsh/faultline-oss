package dev.faultline.platform.messaging;

import dev.faultline.platform.telemetry.Traces;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.tenancy.TenantDirectory;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.support.TransactionTemplate;

final class MessageWork {

  record Source(String system, String topic, String consumer) {}

  private final Inbox inbox;
  private final TransactionTemplate transaction;
  private final TenantDirectory tenants;
  private final MeterRegistry metrics;
  private final Traces traces;

  MessageWork(
      Inbox inbox,
      TransactionTemplate transaction,
      TenantDirectory tenants,
      MeterRegistry metrics,
      Traces traces) {
    this.inbox = inbox;
    this.transaction = transaction;
    this.tenants = tenants;
    this.metrics = metrics;
    this.traces = traces;
  }

  Set<UUID> known(Set<UUID> named) {
    return tenants.known(named);
  }

  void process(
      Source source, UUID tenant, List<Message> messages, Consumer<List<Message>> handler) {
    try {
      traces.handling(
          source.system(),
          source.topic(),
          source.consumer(),
          messages.stream().map(Message::trace).toList(),
          () -> inOneTransaction(source.consumer(), tenant, messages, handler));
    } catch (Error broken) {
      throw new IllegalStateException(broken);
    }
  }

  private void inOneTransaction(
      String consumer, UUID tenant, List<Message> messages, Consumer<List<Message>> handler) {
    TenantContext.run(
        tenant,
        () ->
            transaction.executeWithoutResult(
                status -> {
                  Set<UUID> unseen =
                      inbox.unseen(consumer, tenant, messages.stream().map(Message::id).toList());
                  List<Message> fresh =
                      messages.stream().filter(message -> unseen.remove(message.id())).toList();
                  metrics
                      .counter("faultline.inbox.duplicate", "group", consumer)
                      .increment(messages.size() - fresh.size());
                  if (!fresh.isEmpty()) {
                    handler.accept(fresh);
                  }
                }));
  }

  boolean isOutage(RuntimeException failure) {
    return failure instanceof CannotCreateTransactionException
        || lostItsConnection(failure) && !databaseAnswers();
  }

  static @Nullable Throwable withoutText(Throwable failure) {
    return failure instanceof MessageRefused ? null : failure;
  }

  static boolean neverHeals(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof MessageRefused
          || cause instanceof SQLException sql && refusesTheValue(sql.getSQLState())) {
        return true;
      }
    }
    return false;
  }

  private static boolean refusesTheValue(@Nullable String state) {
    return state != null
        && (state.startsWith("22") || state.equals("23502") || state.equals("23514"));
  }

  private static boolean lostItsConnection(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof DataAccessResourceFailureException
          || cause instanceof CannotCreateTransactionException
          || cause instanceof SQLException sql
              && sql.getSQLState() != null
              && sql.getSQLState().startsWith("08")) {
        return true;
      }
    }
    return false;
  }

  private boolean databaseAnswers() {
    try {
      tenants.known(Set.of());
      return true;
    } catch (DataAccessException away) {
      return false;
    }
  }
}
