package dev.faultline.platform.vault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.faultline.platform.vault.FieldCipher.Place;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class FieldCipherTest {

  private static final byte[] FIRST = key();
  private static final byte[] SECOND = key();
  private static final byte[] PLAIN = "a text to hide".getBytes(StandardCharsets.UTF_8);
  private static final Place HERE =
      new Place(UUID.randomUUID(), "credential_profile", "auth_secret_enc", UUID.randomUUID());

  private final FieldCipher old = new FieldCipher(Map.of(1, FIRST), 1);
  private final FieldCipher current = new FieldCipher(Map.of(1, FIRST, 2, SECOND), 2);

  @Test
  void f08T01_whatWasEncryptedComesBack() {
    String hidden = old.encrypt(PLAIN, HERE);

    assertThat(hidden).startsWith("v1:");
    assertThat(Base64.getDecoder().decode(hidden.substring(3))).hasSize(12 + PLAIN.length + 16);
    assertThat(old.decrypt(hidden, HERE)).isEqualTo(PLAIN);
  }

  @Test
  void f08T01_sameTextIsNeverEncryptedTheSameWay() {
    assertThat(old.encrypt(PLAIN, HERE)).isNotEqualTo(old.encrypt(PLAIN, HERE));
  }

  static Stream<Place> otherPlaces() {
    return Stream.of(
        new Place(UUID.randomUUID(), HERE.table(), HERE.column(), HERE.row()),
        new Place(HERE.tenant(), "source_binding", HERE.column(), HERE.row()),
        new Place(HERE.tenant(), HERE.table(), "priv_secret_enc", HERE.row()),
        new Place(HERE.tenant(), HERE.table(), HERE.column(), UUID.randomUUID()));
  }

  @ParameterizedTest
  @MethodSource("otherPlaces")
  void f08T01_valueMovedToAnotherPlaceIsRefused(Place other) {
    String hidden = old.encrypt(PLAIN, HERE);

    assertThatThrownBy(() -> old.decrypt(hidden, other))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContainingAll(other.table(), other.column(), other.row().toString());
  }

  @Test
  void f08T01_oldKeyStillDecryptsAndTheNewestEncrypts() {
    String hidden = old.encrypt(PLAIN, HERE);

    assertThat(current.decrypt(hidden, HERE)).isEqualTo(PLAIN);
    assertThat(current.encrypt(PLAIN, HERE)).startsWith("v2:");
  }

  @Test
  void changedValueIsRefused() {
    byte[] bytes = Base64.getDecoder().decode(old.encrypt(PLAIN, HERE).substring(3));
    bytes[14] ^= 1;
    String changed = "v1:" + Base64.getEncoder().encodeToString(bytes);

    assertThatThrownBy(() -> old.decrypt(changed, HERE)).isInstanceOf(IllegalStateException.class);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "v1", "v1:", "v1:AAAA", "v1:%%%", "plain words", "v99999999999:AAAA"})
  void textThatNoKeyMadeIsRefusedWithoutBeingShown(String text) {
    assertThatThrownBy(() -> old.decrypt(text, HERE))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageNotContaining("plain words");
  }

  @Test
  void valueOfAnUnknownKeyNamesItsNumber() {
    String hidden = current.encrypt(PLAIN, HERE);

    assertThatThrownBy(() -> old.decrypt(hidden, HERE)).hasMessageContaining("kek-2");
  }

  @Test
  void fingerprintNeedsTheKey() {
    assertThat(old.fingerprint(PLAIN))
        .hasSize(32)
        .isEqualTo(new FieldCipher(Map.of(1, FIRST), 1).fingerprint(PLAIN))
        .isNotEqualTo(new FieldCipher(Map.of(1, SECOND), 1).fingerprint(PLAIN))
        .isNotEqualTo(old.fingerprint(new byte[0]));
  }

  private static byte[] key() {
    byte[] key = new byte[32];
    new SecureRandom().nextBytes(key);
    return key;
  }
}
