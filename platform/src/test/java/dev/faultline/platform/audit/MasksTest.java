package dev.faultline.platform.audit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MasksTest {

  private record Login(String name, @Sensitive String phrase, @Sensitive Integer pin) {}

  @Test
  void f04T04_markedFieldIsNeverWritten() {
    assertThat(Masks.json(Map.of("logins", List.of(new Login("core-1", "open sesame", 4711)))))
        .isEqualTo("{\"logins\":[{\"name\":\"core-1\",\"phrase\":\"***\",\"pin\":\"***\"}]}");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "password",
        "newPassword",
        "snmpCommunity",
        "access_token",
        "clientSecret",
        "authKey",
        "private-key",
        "apiKey"
      })
  void f04T04_fieldWithATellingNameIsNeverWritten(String name) {
    assertThat(Masks.json(Map.of(name, List.of("open sesame"))))
        .isEqualTo("{\"" + name + "\":\"***\"}");
  }

  @Test
  void otherFieldsStayAsTheyAre() {
    assertThat(Masks.json(Map.of("objectKey", "ne-7"))).isEqualTo("{\"objectKey\":\"ne-7\"}");
    assertThat(Masks.json(null)).isNull();
  }
}
