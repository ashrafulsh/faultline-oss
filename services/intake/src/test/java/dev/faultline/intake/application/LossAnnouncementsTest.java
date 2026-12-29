package dev.faultline.intake.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.intake.application.LossNews.Unannounced;
import dev.faultline.intake.domain.Internal;
import dev.faultline.intake.domain.Loss;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.intake.domain.SourceEvent;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.TransientDataAccessResourceException;

class LossAnnouncementsTest {

  private static final Instant NOW = Instant.parse("2027-02-01T10:02:00Z");
  private static final Instant MINUTE = Instant.parse("2027-02-01T10:00:00Z");

  private final List<Unannounced> due = new ArrayList<>();
  private final List<Unannounced> done = new ArrayList<>();
  private final List<SourceEvent> sent = new ArrayList<>();
  private Instant asked;
  private int answered = Integer.MAX_VALUE;
  private boolean isDatabaseAway;

  private final LossAnnouncements announcements =
      new LossAnnouncements(
          new LossNews() {
            @Override
            public List<Unannounced> unannounced(Instant endedBefore, int most) {
              if (isDatabaseAway) {
                throw new TransientDataAccessResourceException("away");
              }
              asked = endedBefore;
              return List.copyOf(due);
            }

            @Override
            public void announced(List<Unannounced> all) {
              done.addAll(all);
            }
          },
          events -> {
            sent.addAll(events);
            return events.stream().limit(answered).toList();
          },
          Clock.fixed(NOW, ZoneOffset.UTC));

  @Test
  void aLossBecomesAnInternalEventOfItsSource() {
    Unannounced one = lost(1_204);

    announcements.announce();

    assertThat(sent)
        .singleElement()
        .satisfies(
            event -> {
              assertThat(event.messageId()).isEqualTo(one.id());
              assertThat(event.receivedAt()).isEqualTo(one.changedAt());
              assertThat(event.tenantId()).isEqualTo(one.loss().tenant());
              assertThat(event.sourceId()).isEqualTo(one.loss().source());
              assertThat(event.elementId()).isEqualTo(one.loss().element());
              assertThat(event.channel()).isEqualTo(SourceChannel.INTERNAL);
              assertThat(event.repeatCount()).isEqualTo(1);
              assertThat(event.internal())
                  .isEqualTo(
                      new Internal(
                          "faultline.intake.loss",
                          "CRITICAL",
                          Loss.Reason.SPOOL_FULL,
                          1_204,
                          MINUTE.plusSeconds(3),
                          MINUTE.plusSeconds(50)));
            });
    assertThat(done).containsExactly(one);
  }

  @Test
  void onlyMinutesWhoseLastCountsAreStoredAreAskedFor() {
    announcements.announce();

    assertThat(asked).isEqualTo(NOW.minusSeconds(75));
    assertThat(sent).isEmpty();
  }

  @Test
  void whatKafkaDidNotTakeStaysForTheNextTime() {
    Unannounced first = lost(1);
    lost(2);
    answered = 1;

    announcements.announce();

    assertThat(done).containsExactly(first);
  }

  @Test
  void aDatabaseThatIsAwayDoesNotEndTheJob() {
    isDatabaseAway = true;
    announcements.announce();
    isDatabaseAway = false;
    Unannounced one = lost(1);

    announcements.announce();

    assertThat(done).containsExactly(one);
  }

  private Unannounced lost(long count) {
    Unannounced one =
        new Unannounced(
            UUID.randomUUID(),
            NOW.minusSeconds(5),
            new Loss(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                MINUTE,
                Loss.Reason.SPOOL_FULL,
                MINUTE.plusSeconds(3),
                MINUTE.plusSeconds(50),
                count));
    due.add(one);
    return one;
  }
}
