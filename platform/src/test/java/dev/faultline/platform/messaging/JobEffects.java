package dev.faultline.platform.messaging;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class JobEffects implements JobConsumer {

  static final String QUEUE = "fault.probe-job";

  record Data(UUID tenantId, int number, int failures) {}

  private final JdbcTemplate database;
  private final Map<UUID, AtomicInteger> tries = new ConcurrentHashMap<>();

  JobEffects(JdbcTemplate database) {
    this.database = database;
  }

  @Override
  public String queue() {
    return QUEUE;
  }

  @Override
  public void handle(Message job) {
    Data data = job.as(Data.class);
    if (tries.computeIfAbsent(job.id(), id -> new AtomicInteger()).incrementAndGet()
        <= data.failures()) {
      throw new IllegalStateException("fails on purpose");
    }
    database.update(
        """
        insert into probe_effect (tenant_id, consumer, message_id, msg_key, number)
        values (?, ?, ?, ?, ?)
        """,
        job.tenantId(),
        QUEUE,
        job.id(),
        job.key(),
        data.number());
  }

  int tries(UUID job) {
    AtomicInteger counted = tries.get(job);
    return counted == null ? 0 : counted.get();
  }
}
