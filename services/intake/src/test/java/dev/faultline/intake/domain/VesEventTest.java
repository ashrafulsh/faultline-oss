package dev.faultline.intake.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class VesEventTest {

  private static final UUID SOURCE = UUID.fromString("6ba7b810-9dad-11d1-80b4-00c04fd430c8");
  private static final Instant TIME = Instant.parse("2027-01-01T00:00:00.000001Z");

  @Test
  void idIsAUuidOfVersion8ThatAnybodyCanMakeAgain() {
    UUID id = event("cell-down-1", 7, TIME).idFrom(SOURCE);

    assertThat(id).isEqualTo(UUID.fromString("2f471715-cc52-83d0-b822-b0277011fdd2"));
    assertThat(id.version()).isEqualTo(8);
    assertThat(id.variant()).isEqualTo(2);
    assertThat(event("cell-down-1", 7, TIME).idFrom(SOURCE)).isEqualTo(id);
  }

  @Test
  void eachPartOfTheIdentityMakesAnotherId() {
    UUID id = event("1", 7, TIME).idFrom(SOURCE);

    assertThat(event("2", 7, TIME).idFrom(SOURCE)).isNotEqualTo(id);
    assertThat(event("1", 8, TIME).idFrom(SOURCE)).isNotEqualTo(id);
    assertThat(event("1", 7, TIME.plusNanos(1_000)).idFrom(SOURCE)).isNotEqualTo(id);
    assertThat(event("1", 7, TIME).idFrom(UUID.randomUUID())).isNotEqualTo(id);
    assertThat(event("/1", 7, TIME).idFrom(SOURCE)).isNotEqualTo(id);
  }

  private static VesEvent event(String id, long sequence, Instant time) {
    return new VesEvent(id, sequence, time, Map.of());
  }
}
