package dev.faultline.inventory.adapter.in.rabbit;

import dev.faultline.inventory.application.Imports;
import dev.faultline.platform.messaging.JobConsumer;
import dev.faultline.platform.messaging.Message;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
class ImportJobs implements JobConsumer {

  record ImportJob(UUID importId) {}

  private final Imports imports;
  private final MeterRegistry metrics;

  ImportJobs(Imports imports, MeterRegistry metrics) {
    this.imports = imports;
    this.metrics = metrics;
  }

  @Override
  public String queue() {
    return "inventory.import-job";
  }

  @Override
  public void handle(Message job) {
    imports
        .goOn(job.as(ImportJob.class).importId())
        .ifPresent(
            done ->
                metrics
                    .timer(
                        "faultline.inventory.import",
                        "mode",
                        done.mode().name(),
                        "state",
                        done.state().name())
                    .record(Duration.between(done.createdAt(), done.movedAt())));
  }
}
