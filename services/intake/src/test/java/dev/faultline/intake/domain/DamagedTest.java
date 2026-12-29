package dev.faultline.intake.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DamagedTest {

  private static final UUID TENANT = UUID.randomUUID();
  private static final UUID SOURCE = UUID.randomUUID();
  private static final String EVENT =
      "\1\2{\"messageId\":\"x\",\"tenantId\":\"%s\",\"sourceId\":\"%s\",\"receivedAt\":\"%s\",\"\7"
          .formatted(TENANT, SOURCE, "2026-12-29T10:00:00.123Z");

  @Test
  void whoseEventItWasIsReadWhenThatPartIsWhole() {
    assertThat(damaged(EVENT))
        .isEqualTo(new Damaged(TENANT, SOURCE, Instant.parse("2026-12-29T10:00:00.123Z")));
  }

  @Test
  void anUnreadableIdOrTimeBelongsToNobody() {
    Damaged nobody = new Damaged(new UUID(0, 0), new UUID(0, 0), null);

    assertThat(damaged(EVENT.replace("tenantId", "tenantIe"))).isEqualTo(nobody);
    assertThat(damaged(EVENT.replace("12-29T", "13-29T"))).isEqualTo(nobody);
    assertThat(damaged(EVENT.replace(SOURCE.toString(), "-".repeat(36)))).isEqualTo(nobody);
    assertThat(damaged("")).isEqualTo(nobody);
  }

  private static Damaged damaged(String content) {
    return Damaged.of(content.getBytes(StandardCharsets.ISO_8859_1));
  }
}
