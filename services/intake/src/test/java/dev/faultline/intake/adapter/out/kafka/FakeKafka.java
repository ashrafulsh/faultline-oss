package dev.faultline.intake.adapter.out.kafka;

import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.TimeoutException;
import org.mockito.ArgumentMatchers;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

class FakeKafka {

  final KafkaTemplate<String, String> template = mock();
  private final List<String> stored = new ArrayList<>();
  private final List<CompletableFuture<SendResult<String, String>>> unanswered = new ArrayList<>();
  private Predicate<String> isStored = value -> true;
  private RuntimeException failure = new TimeoutException("away");
  private boolean isSilent;
  private int flushes;

  FakeKafka() {
    when(template.send(ArgumentMatchers.<ProducerRecord<String, String>>any()))
        .thenAnswer(call -> take(call.<ProducerRecord<String, String>>getArgument(0).value()));
    doAnswer(
            call -> {
              giveUp();
              return null;
            })
        .when(template)
        .flush();
  }

  private synchronized CompletableFuture<SendResult<String, String>> take(String value) {
    if (isSilent) {
      CompletableFuture<SendResult<String, String>> later = new CompletableFuture<>();
      unanswered.add(later);
      return later;
    }
    if (!isStored.test(value)) {
      return CompletableFuture.failedFuture(failure);
    }
    stored.add(value);
    return CompletableFuture.completedFuture(null);
  }

  private void giveUp() {
    List<CompletableFuture<SendResult<String, String>>> all;
    synchronized (this) {
      all = List.copyOf(unanswered);
      unanswered.clear();
      flushes++;
    }
    all.forEach(one -> one.completeExceptionally(new TimeoutException("no answer")));
  }

  synchronized void storesOnly(Predicate<String> which) {
    isStored = which;
    isSilent = false;
  }

  synchronized void isAway() {
    isStored = value -> false;
    isSilent = false;
  }

  synchronized void refuses(RuntimeException why, Predicate<String> which) {
    failure = why;
    isStored = which.negate();
  }

  synchronized void saysNothing() {
    isSilent = true;
  }

  synchronized void isBack() {
    isStored = value -> true;
    isSilent = false;
  }

  synchronized int flushes() {
    return flushes;
  }

  synchronized List<String> stored() {
    return List.copyOf(stored);
  }
}
