package dev.faultline.intake.adapter.out.kafka;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.springframework.kafka.core.KafkaTemplate;

final class Answers {

  private Answers() {}

  static void awaitOrGiveUpAll(
      KafkaTemplate<?, ?> kafka, List<? extends CompletableFuture<?>> answers, long nanos) {
    boolean isAnswered =
        CompletableFuture.allOf(answers.toArray(CompletableFuture[]::new))
            .handle((stored, failure) -> true)
            .completeOnTimeout(false, nanos, TimeUnit.NANOSECONDS)
            .join();
    if (!isAnswered) {
      kafka.getProducerFactory().reset();
    }
  }
}
