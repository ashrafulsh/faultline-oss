package dev.faultline.platform.messaging;

import dev.faultline.platform.tenancy.TenantContext;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class Effects implements EventConsumer {

  static final String TOPIC = "fault.probe-noted.v1";
  static final String GROUP = "fault-recorder";

  record Data(int number, int failures) {}

  private final JdbcTemplate database;
  private final TransactionTemplate transaction;
  private final Map<UUID, AtomicInteger> tries = new ConcurrentHashMap<>();

  Effects(JdbcTemplate database, TransactionTemplate transaction) {
    this.database = database;
    this.transaction = transaction;
  }

  @Override
  public String group() {
    return GROUP;
  }

  @Override
  public String topic() {
    return TOPIC;
  }

  @Override
  public void handle(List<Message> messages) {
    messages.forEach(this::refuseThePoisoned);
    database.batchUpdate(
        """
        insert into probe_effect (tenant_id, consumer, message_id, msg_key, number)
        values (?, ?, ?, ?, ?)
        """,
        messages.stream()
            .map(
                message ->
                    new Object[] {
                      message.tenantId(),
                      GROUP,
                      message.id(),
                      message.key(),
                      message.as(Data.class).number()
                    })
            .toList());
  }

  private void refuseThePoisoned(Message message) {
    int before = tries.computeIfAbsent(message.id(), id -> new AtomicInteger()).getAndIncrement();
    if (before < message.as(Data.class).failures()) {
      throw new IllegalStateException("poisoned on purpose");
    }
  }

  int tries(UUID message) {
    AtomicInteger counted = tries.get(message);
    return counted == null ? 0 : counted.get();
  }

  List<Integer> numbers(UUID tenant, String key) {
    return inTenant(
        tenant,
        () ->
            database.queryForList(
                "select number from probe_effect where consumer = ? and msg_key = ? order by id",
                Integer.class,
                GROUP,
                key));
  }

  <T> T inTenant(UUID tenant, Supplier<T> work) {
    return TenantContext.call(tenant, () -> transaction.execute(status -> work.get()));
  }
}
