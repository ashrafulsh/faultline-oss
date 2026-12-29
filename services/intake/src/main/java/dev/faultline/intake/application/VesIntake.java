package dev.faultline.intake.application;

import dev.faultline.intake.application.Arrivals.Content;
import dev.faultline.intake.application.EventPublisher.Receipt;
import dev.faultline.intake.domain.Binding;
import dev.faultline.intake.domain.Rejection;
import dev.faultline.intake.domain.Sender;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.intake.domain.SourceSeq;
import dev.faultline.intake.domain.Trust;
import dev.faultline.intake.domain.VesEvent;
import dev.faultline.intake.domain.VesLogin;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

@Component
public class VesIntake {

  private static final VesLogin NOBODY =
      new VesLogin(new Sender(new UUID(0, 0), new UUID(0, 0), null, null), Binding.hash(""));

  private final LiveRegistry sources;
  private final Arrivals arrivals;
  private final SourceTraffic traffic;
  private final WrongSecrets wrong;
  private final VesRepeats repeats;
  private final IntakeCounts counts;

  VesIntake(
      LiveRegistry sources,
      Arrivals arrivals,
      SourceTraffic traffic,
      WrongSecrets wrong,
      VesRepeats repeats,
      IntakeCounts counts) {
    this.sources = sources;
    this.arrivals = arrivals;
    this.traffic = traffic;
    this.wrong = wrong;
    this.repeats = repeats;
    this.counts = counts;
  }

  public boolean isReady() {
    return sources.isLoaded() && arrivals.isRunning();
  }

  public long secondsToWait(String user, String address) {
    return wrong.secondsToWait(user, address);
  }

  public Optional<Sender> login(String user, String secret, String address) {
    Optional<VesLogin> known = sources.current().ves(user);
    boolean isOpen = known.orElse(NOBODY).opens(secret);
    if (known.isEmpty()) {
      rejected(null, Rejection.UNKNOWN_USER);
      return Optional.empty();
    }
    Sender sender = known.get().sender();
    if (!isOpen) {
      wrong.wrong(user, address);
      rejected(sender, Rejection.WRONG_SECRET);
      return Optional.empty();
    }
    wrong.right(user, address);
    return Optional.of(sender);
  }

  public void malformed(Sender sender) {
    rejected(sender, Rejection.MALFORMED);
  }

  private void rejected(@Nullable Sender sender, Rejection reason) {
    counts.rejected(reason);
    traffic.rejected(sender, reason);
  }

  public CompletableFuture<Boolean> receive(Sender sender, List<VesEvent> events, long heldBytes) {
    Map<UUID, VesEvent> perId = new LinkedHashMap<>();
    events.forEach(event -> perId.putIfAbsent(event.idFrom(sender.source()), event));
    Set<UUID> claimed = repeats.claim(sender.source(), perId.keySet()).orElse(null);
    if (claimed == null) {
      return CompletableFuture.completedFuture(false);
    }
    counts.repeated(events.size() - claimed.size());
    if (claimed.isEmpty()) {
      return CompletableFuture.completedFuture(true);
    }
    CompletableFuture<Boolean> areStored = new CompletableFuture<>();
    Delivery delivery = new Delivery(sender.source(), claimed, areStored);
    Receipt receipt =
        new Receipt(
            heldBytes / claimed.size(), () -> delivery.end(true), () -> delivery.end(false));
    Instant now = arrivals.now();
    try {
      claimed.forEach(id -> accept(now, sender, id, perId.get(id), receipt));
    } catch (RuntimeException failure) {
      repeats.end(sender.source(), claimed, false);
      throw failure;
    }
    return areStored;
  }

  private void accept(Instant now, Sender sender, UUID id, VesEvent event, Receipt receipt) {
    arrivals.accept(
        now,
        sender,
        Trust.HIGH,
        SourceChannel.VES,
        new Content(
            id,
            event.time(),
            new SourceSeq(null, null, event.sequence(), event.id()),
            false,
            null,
            null,
            event.content()),
        receipt);
  }

  private final class Delivery {

    private final UUID source;
    private final Set<UUID> ids;
    private final CompletableFuture<Boolean> result;
    private final AtomicInteger left;
    private final AtomicBoolean isWhole = new AtomicBoolean(true);

    Delivery(UUID source, Set<UUID> ids, CompletableFuture<Boolean> result) {
      this.source = source;
      this.ids = ids;
      this.result = result;
      left = new AtomicInteger(ids.size());
    }

    void end(boolean isStored) {
      if (!isStored) {
        isWhole.set(false);
      }
      if (left.decrementAndGet() == 0) {
        repeats.end(source, ids, isWhole.get());
        result.complete(isWhole.get());
      }
    }
  }
}
