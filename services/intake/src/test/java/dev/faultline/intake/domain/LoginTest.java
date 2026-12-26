package dev.faultline.intake.domain;

import static dev.faultline.intake.domain.AuthProtocol.SHA_256;
import static dev.faultline.intake.domain.KeyExtension.STANDARD;
import static dev.faultline.intake.domain.PrivacyProtocol.AES_128;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LoginTest {

  private static final String FIRST = "x".repeat(8);
  private static final String SECOND = "y".repeat(64);

  @Test
  void goodLoginHasNoFaultAndAnEmptyOneNamesEveryField() {
    assertThat(new Login(" Core routers ", "nms.v-1_x", SHA_256, AES_128, STANDARD).faults())
        .isEmpty();
    assertThat(new Login(null, null, null, null, null).faults())
        .containsOnlyKeys("name", "userName", "authProtocol", "privacyProtocol", "keyExtension");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "with space", "a/b", "é", "123456789012345678901234567890123"})
  void userNameThatADeviceCannotHoldIsRefused(String user) {
    assertThat(new Login("a", user, SHA_256, AES_128, STANDARD).faults())
        .containsOnlyKeys("userName");
  }

  @Test
  void passphrasesHave8To64SignsAndDiffer() {
    assertThat(new Passphrases(FIRST, SECOND).faults()).isEmpty();
    assertThat(new Passphrases(FIRST, FIRST).faults()).containsOnlyKeys("privacyPassphrase");
    assertThat(new Passphrases("x".repeat(7), SECOND).faults()).containsOnlyKeys("authPassphrase");
    assertThat(new Passphrases(FIRST, SECOND + "y").faults()).containsOnlyKeys("privacyPassphrase");
    assertThat(new Passphrases(FIRST, "ö".repeat(8)).faults())
        .containsOnlyKeys("privacyPassphrase");
    assertThat(new Passphrases(FIRST, null).faults()).containsOnlyKeys("privacyPassphrase");
  }

  @Test
  void oneOfTwoPassphrasesCountsAsGiven() {
    assertThat(new Passphrases(FIRST, null).areGiven()).isTrue();
    assertThat(new Passphrases(null, FIRST).areGiven()).isTrue();
    assertThat(new Passphrases(null, null).areGiven()).isFalse();
  }

  @Test
  void f08T10_textOfThePassphrasesHidesThem() {
    assertThat(new Passphrases(FIRST, SECOND).toString()).doesNotContain(FIRST).doesNotContain("y");
  }
}
