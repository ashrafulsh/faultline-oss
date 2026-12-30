package dev.faultline.intake.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willDoNothing;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import dev.faultline.intake.application.SourceStateStore.Change;
import dev.faultline.intake.application.SourceStateStore.Heard;
import dev.faultline.intake.domain.Sender;
import dev.faultline.intake.domain.SourceState.Word;
import dev.faultline.platformtest.MovingClock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.TransientDataAccessResourceException;

class SourceWatchTest {

  private static final Instant NOW = Instant.parse("2027-01-01T00:00:00Z");

  private final MovingClock clock = new MovingClock(NOW);
  private final SourceStateStore store = mock();
  private final SourceStates states = mock();
  private final SourceWatch watch = new SourceWatch(store, states, clock);
  private final Sender sender = new Sender(UUID.randomUUID(), UUID.randomUUID(), null, null);

  @Test
  void manyEventsOfASourceAreWrittenOnceWithTheNewestMoment() {
    watch.heard(sender, NOW.plusSeconds(2), true);
    watch.heard(sender, NOW.plusSeconds(1), false);

    watch.look();
    watch.look();

    ArgumentCaptor<Collection<Heard>> written = ArgumentCaptor.captor();
    verify(store, times(1)).heard(written.capture());
    assertThat(written.getValue())
        .containsExactly(new Heard(sender.source(), sender.tenant(), NOW.plusSeconds(2), true));
  }

  @Test
  void nobodyIsCalledSilentWhileTheDatabaseDoesNotKnowWhoWasHeard() {
    willThrow(new TransientDataAccessResourceException("away"))
        .willDoNothing()
        .given(store)
        .heard(anyCollection());
    watch.heard(sender, NOW, false);

    watch.look();

    verify(store, never()).due(any(), any(), anyInt());

    watch.look();

    verify(store, times(2)).heard(anyCollection());
    verify(store).due(NOW, NOW, SourceWatch.AT_ONCE);
  }

  @Test
  void oneOperatorWhoseChangesAreRefusedStopsNobodyElse() {
    clock.advance(Duration.ofMinutes(1));
    Change first = change();
    Change second = change();
    given(store.due(any(), eq(NOW), anyInt())).willReturn(List.of(first, second));
    willThrow(new TransientDataAccessResourceException("away"))
        .given(states)
        .change(eq(List.of(first)), any());
    willDoNothing().given(states).change(eq(List.of(second)), any());

    watch.look();

    verify(states).change(List.of(first), NOW.plusSeconds(60));
    verify(states).change(List.of(second), NOW.plusSeconds(60));
  }

  private static Change change() {
    return new Change(UUID.randomUUID(), UUID.randomUUID(), null, Word.SILENT, false, null, null);
  }
}
