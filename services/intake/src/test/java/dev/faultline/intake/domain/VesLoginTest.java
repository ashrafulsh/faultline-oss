package dev.faultline.intake.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class VesLoginTest {

  private static final Sender SENDER =
      new Sender(UUID.randomUUID(), UUID.randomUUID(), null, UUID.randomUUID());

  @Test
  void onlyTheWholeSecretOpens() {
    VesLogin login = new VesLogin(SENDER, Binding.hash("invented-secret"));

    assertThat(login.opens("invented-secret")).isTrue();
    assertThat(login.opens("invented-secreT")).isFalse();
    assertThat(login.opens("invented-secret ")).isFalse();
    assertThat(login.opens("")).isFalse();
    assertThat(login.opens(Binding.hash("invented-secret"))).isFalse();
  }
}
