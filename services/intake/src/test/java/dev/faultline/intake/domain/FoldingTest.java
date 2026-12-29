package dev.faultline.intake.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.intake.domain.Folding.Folded;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class FoldingTest {

  private static final UUID TENANT = new UUID(1, 1);
  private static final UUID SOURCE = new UUID(2, 2);
  private static final Instant START = Instant.parse("2027-01-01T00:00:00Z");

  private final Folding<Integer> folding = new Folding<>();
  private int made;

  @Test
  void f10T01_neighboursBecomeOneAndTheOrderStays() {
    List<Folded<Integer>> out = new ArrayList<>(busy());
    out.clear();
    for (String kind : "A A A B B A".split(" ")) {
      out.addAll(folding.add(event(kind, START.plusMillis(100 + made)), made - 1));
    }
    out.addAll(folding.rest());

    assertThat(out).extracting(FoldingTest::kind).containsExactly("A", "B", "A");
    assertThat(out).extracting(one -> one.event().repeatCount()).containsExactly(3, 2, 1);
    assertThat(out.stream().map(Folded::parts).flatMap(List::stream).toList())
        .isEqualTo(IntStream.range(Folding.UNFOLDED, Folding.UNFOLDED + 6).boxed().toList());
  }

  @Test
  void oneFoldedEventKnowsItsFirstAndItsLast() {
    busy();
    SourceEvent first = event("A", START.plusMillis(300));
    SourceEvent last = event("A", START.plusMillis(400));
    folding.add(first, 1);
    folding.add(last, 2);

    SourceEvent folded = folding.rest().getFirst().event();

    assertThat(folded.firstReceivedAt()).isEqualTo(first.receivedAt());
    assertThat(folded.receivedAt()).isEqualTo(last.receivedAt());
    assertThat(folded.messageId()).isEqualTo(last.messageId());
    assertThat(folded.sourceSeq()).isEqualTo(last.sourceSeq());
  }

  @Test
  void aClockThatStepsBackMakesNoSpanThatEndsBeforeItBegins() {
    busy();
    SourceEvent late = event("A", START.plusMillis(400));
    SourceEvent early = event("A", START.plusMillis(300));
    folding.add(late, 1);
    folding.add(early, 2);

    SourceEvent folded = folding.rest().getFirst().event();

    assertThat(folded.firstReceivedAt()).isEqualTo(folded.receivedAt());
  }

  @Test
  void aQuietSourceIsNeverFolded() {
    for (int second = 0; second < 3; second++) {
      for (int i = 0; i < Folding.UNFOLDED; i++) {
        assertThat(folding.add(event("A", START.plusSeconds(second).plusMillis(i)), i))
            .singleElement()
            .extracting(one -> one.event().repeatCount())
            .isEqualTo(1);
      }
    }
    assertThat(folding.rest()).isEmpty();
  }

  @Test
  void whatWasHeldGoesBeforeTheFirstEventOfAQuietSecond() {
    busy();
    folding.add(event("A", START.plusMillis(900)), 7);

    assertThat(folding.add(event("B", START.plusMillis(1_100)), 8))
        .extracting(FoldingTest::kind)
        .containsExactly("A", "B");
    assertThat(folding.rest()).isEmpty();
  }

  @Test
  void nothingWaitsLongerThanAWindow() {
    busy();
    folding.add(event("A", START.plusMillis(200)), 1);
    folding.add(event("A", START.plusMillis(900)), 2);

    assertThat(folding.overdue(START.plusMillis(200).plus(Folding.WINDOW).minusMillis(1)))
        .isEmpty();
    assertThat(folding.overdue(START.plusMillis(200).plus(Folding.WINDOW)))
        .singleElement()
        .extracting(one -> one.event().repeatCount())
        .isEqualTo(2);
    assertThat(folding.rest()).isEmpty();
  }

  @Test
  void oneEnvelopeHoldsNoMoreThanItsMost() {
    busy();
    List<Folded<Integer>> out = new ArrayList<>();
    for (int i = 0; i <= Folding.MOST; i++) {
      out.addAll(folding.add(event("A", START.plusMillis(500)), i));
    }
    out.addAll(folding.rest());

    assertThat(out).extracting(one -> one.event().repeatCount()).containsExactly(Folding.MOST, 1);
  }

  @Test
  void eventsOfTwoMinutesAreNeverOne() {
    Instant end = START.plusSeconds(59);
    for (int i = 0; i < Folding.UNFOLDED; i++) {
      folding.add(event("A", end.plusMillis(i)), i);
    }
    folding.add(event("A", end.plusMillis(999)), 1);

    List<Folded<Integer>> out = new ArrayList<>();
    for (int i = 0; i <= Folding.UNFOLDED; i++) {
      out.addAll(folding.add(event("A", end.plusMillis(1_000 + i)), i));
    }
    out.addAll(folding.rest());

    assertThat(out)
        .allSatisfy(
            one ->
                assertThat(minute(one.event().firstReceivedAt()))
                    .isEqualTo(minute(one.event().receivedAt())));
  }

  @Test
  void anotherValueTrustOrElementIsAnotherEvent() {
    SourceEvent one = event("A", START);
    assertThat(Folding.isSame(one, event("A", START.plusMillis(5)))).isTrue();
    assertThat(Folding.isSame(one, event("B", START))).isFalse();
    assertThat(Folding.isSame(one, with(one, Trust.LOW, one.elementId(), one.channel(), false)))
        .isFalse();
    assertThat(Folding.isSame(one, with(one, one.trust(), new UUID(9, 9), one.channel(), false)))
        .isFalse();
    assertThat(
            Folding.isSame(
                one, with(one, one.trust(), one.elementId(), SourceChannel.SNMP_INFORM, false)))
        .isFalse();
    assertThat(Folding.isSame(one, with(one, one.trust(), one.elementId(), one.channel(), true)))
        .isFalse();
  }

  @Test
  void f10T01_unfoldingGivesTheOrderBack() {
    Random random = new Random(20_261_228);
    for (int stream = 0; stream < 5_000; stream++) {
      Folding<Integer> one = new Folding<>();
      List<String> sent = new ArrayList<>();
      List<Folded<Integer>> out = new ArrayList<>();
      Instant at = START;
      int kinds = 1 + random.nextInt(3);
      for (int i = 0; i < 120; i++) {
        at = at.plusMillis(random.nextInt(random.nextInt(20) == 0 ? 900 : 8));
        if (random.nextInt(10) == 0) {
          out.addAll(one.overdue(at));
        }
        String kind = List.of("raise", "clear", "other").get(random.nextInt(kinds));
        sent.add(kind);
        out.addAll(one.add(event(kind, at), i));
      }
      out.addAll(one.rest());

      assertThat(
              out.stream()
                  .flatMap(
                      folded ->
                          Collections.nCopies(folded.event().repeatCount(), kind(folded)).stream())
                  .toList())
          .as("stream %d", stream)
          .isEqualTo(sent);
      assertThat(out.stream().map(Folded::parts).flatMap(List::stream).toList())
          .isEqualTo(IntStream.range(0, 120).boxed().toList());
      assertThat(out)
          .allSatisfy(
              folded ->
                  assertThat(
                          Duration.between(
                              folded.event().firstReceivedAt(), folded.event().receivedAt()))
                      .isLessThanOrEqualTo(Folding.WINDOW));
    }
  }

  private List<Folded<Integer>> busy() {
    return Stream.generate(() -> folding.add(event("X", START.plusMillis(made)), made - 1))
        .limit(Folding.UNFOLDED)
        .flatMap(List::stream)
        .toList();
  }

  private static long minute(Instant at) {
    return Math.floorDiv(at.getEpochSecond(), 60);
  }

  private static String kind(Folded<?> folded) {
    return folded.event().snmp().trapOid();
  }

  private SourceEvent event(String kind, Instant at) {
    made++;
    return new SourceEvent(
        new UUID(3, made),
        TENANT,
        SOURCE,
        null,
        Trust.HIGH,
        SourceChannel.SNMP_TRAP,
        at,
        null,
        new SourceSeq(1, (long) made, null, null),
        1,
        at,
        false,
        new Snmp(kind, List.of()),
        null,
        null,
        null);
  }

  private static SourceEvent with(
      SourceEvent one, Trust trust, UUID element, SourceChannel channel, boolean truncated) {
    return new SourceEvent(
        one.messageId(),
        one.tenantId(),
        one.sourceId(),
        element,
        trust,
        channel,
        one.receivedAt(),
        one.sourceTime(),
        one.sourceSeq(),
        1,
        one.receivedAt(),
        truncated,
        one.snmp(),
        one.syslog(),
        one.ves(),
        one.internal());
  }
}
