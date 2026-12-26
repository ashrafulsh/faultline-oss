package dev.faultline.simnet;

import dev.faultline.simnet.Operator.Message;
import dev.faultline.simnet.Operator.Moment;
import dev.faultline.simnet.Plan.Event;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

final class Run implements Runnable {

  enum State {
    RUNNING,
    DONE,
    STOPPED,
    FAILED
  }

  record View(String runId, String scenario, State state, int events, long sent, long failed) {}

  private record Waiting(Event event, Message message) {}

  private static final int LONGEST_END = 10;

  private final String id;
  private final String scenario;
  private final int size;
  private final Function<String, Operator> operators;
  private final double speed;
  private final Tally tally;
  private final Clock clock;
  private final CountDownLatch stop = new CountDownLatch(1);
  private final CountDownLatch ended = new CountDownLatch(1);
  private final PriorityQueue<Waiting> late =
      new PriorityQueue<>(Comparator.comparing(waiting -> waiting.event().sentAt()));
  private List<Event> events;
  private volatile State state = State.RUNNING;
  private volatile long sent;
  private volatile long failed;
  private long begun;

  Run(
      String id,
      String scenario,
      Plan plan,
      Function<String, Operator> operators,
      double speed,
      Tally tally,
      Clock clock) {
    this.id = id;
    this.scenario = scenario;
    events = plan.events();
    size = events.size();
    this.operators = operators;
    this.speed = speed;
    this.tally = tally;
    this.clock = clock;
  }

  @Override
  public void run() {
    try {
      events.stream().map(Event::element).distinct().toList().parallelStream()
          .forEach(element -> operators.apply(element).device(element));
      state = play() ? State.DONE : State.STOPPED;
    } catch (InterruptedException interrupted) {
      state = State.STOPPED;
      Thread.currentThread().interrupt();
    } catch (RuntimeException broken) {
      state = State.FAILED;
      System.err.println("run " + id + " of " + scenario + " failed: " + broken);
    } finally {
      events = List.of();
      late.clear();
      ended.countDown();
    }
  }

  void stop() {
    stop.countDown();
  }

  void stopAndWait() throws InterruptedException {
    stop();
    ended.await(LONGEST_END, TimeUnit.SECONDS);
  }

  View view() {
    return new View(id, scenario, state, size, sent, failed);
  }

  private boolean play() throws InterruptedException {
    begun = System.nanoTime();
    Instant start = clock.instant();
    Duration length = events.isEmpty() ? Duration.ZERO : events.getLast().at();
    Instant firstPeriodEnd = start.minus(length.minus(shortened(length)));
    long period = Messages.PERIOD.toSeconds();
    Instant periodEnd =
        Instant.ofEpochSecond(Math.floorDiv(firstPeriodEnd.getEpochSecond(), period) * period);
    for (Event event : events) {
      if (!sendLate(event.at()) || !waitUntil(event.at())) {
        return false;
      }
      Moment moment =
          new Moment(
              start.plus(shortened(event.begin())).plus(event.clockOffset()),
              start.plus(shortened(event.at())).plus(event.clockOffset()),
              periodEnd.plus(event.at()));
      operators
          .apply(event.element())
          .happen(event, moment)
          .ifPresent(
              message -> {
                if (event.sentAt().equals(event.at())) {
                  send(event, message);
                } else {
                  late.add(new Waiting(event, message));
                }
              });
    }
    return sendLate(null);
  }

  private boolean sendLate(Duration until) throws InterruptedException {
    while (!late.isEmpty()
        && (until == null || late.peek().event().sentAt().compareTo(until) <= 0)) {
      if (!waitUntil(late.peek().event().sentAt())) {
        return false;
      }
      Waiting due = late.remove();
      send(due.event(), due.message());
    }
    return true;
  }

  private void send(Event event, Message message) {
    if (operators.apply(event.element()).device(event.element()).isMuted()) {
      return;
    }
    for (int copy = 0; copy < event.copies(); copy++) {
      try {
        message.sending().send();
      } catch (IOException refused) {
        failed++;
        continue;
      }
      sent++;
      tally.add(scenario, message.channel(), event.kind());
    }
  }

  private boolean waitUntil(Duration at) throws InterruptedException {
    long left = shortened(at).toNanos() - (System.nanoTime() - begun);
    return !stop.await(Math.max(left, 0), TimeUnit.NANOSECONDS);
  }

  private Duration shortened(Duration time) {
    return speed == 1 ? time : Duration.ofNanos((long) (time.toNanos() / speed));
  }
}
