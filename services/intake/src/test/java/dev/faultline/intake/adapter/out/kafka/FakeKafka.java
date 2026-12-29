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
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

class FakeKafka {

  private record Unanswered(String value, CompletableFuture<SendResult<String, String>> answer) {}

  final KafkaTemplate<String, String> template = mock();
  private final List<String> stored = new ArrayList<>();
  private final List<Unanswered> unanswered = new ArrayList<>();
  private Predicate<String> isStored = value -> true;
  private RuntimeException failure = new TimeoutException("away");
  private boolean isSilent;
  private boolean isThrown;
  private boolean isClosed;

  FakeKafka() {
    when(template.send(ArgumentMatchers.<ProducerRecord<String, String>>any()))
        .thenAnswer(call -> take(call.<ProducerRecord<String, String>>getArgument(0).value()));
    doAnswer(
            call -> {
              expire();
              return null;
            })
        .when(template)
        .flush();
  }

  private synchronized CompletableFuture<SendResult<String, String>> take(String value) {
    if (isClosed) {
      isClosed = false;
      throw new IllegalStateException("the producer has been closed");
    }
    if (isSilent) {
      CompletableFuture<SendResult<String, String>> later = new CompletableFuture<>();
      unanswered.add(new Unanswered(value, later));
      return later;
    }
    if (!isStored.test(value)) {
      if (isThrown) {
        throw new KafkaException("send failed", failure);
      }
      return CompletableFuture.failedFuture(failure);
    }
    stored.add(value);
    return CompletableFuture.completedFuture(null);
  }

  private void expire() {
    List<Unanswered> all = taken();
    if (!all.isEmpty()) {
      all.getFirst().answer().completeExceptionally(new TimeoutException("no answer"));
      all.stream().skip(1).forEach(this::store);
    }
  }

  private synchronized void store(Unanswered one) {
    stored.add(one.value());
    one.answer().complete(null);
  }

  private synchronized List<Unanswered> taken() {
    List<Unanswered> all = List.copyOf(unanswered);
    unanswered.clear();
    return all;
  }

  void close() {
    taken()
        .forEach(
            one -> one.answer().completeExceptionally(new TimeoutException("the producer closed")));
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

  synchronized void throwsAtOnce(RuntimeException why, Predicate<String> which) {
    refuses(why, which);
    isThrown = true;
  }

  synchronized void isClosedForOneEvent() {
    isClosed = true;
  }

  synchronized void saysNothing() {
    isSilent = true;
  }

  synchronized void isBack() {
    isStored = value -> true;
    isSilent = false;
    taken().forEach(this::store);
  }

  synchronized int unanswered() {
    return unanswered.size();
  }

  synchronized List<String> stored() {
    return List.copyOf(stored);
  }
}
