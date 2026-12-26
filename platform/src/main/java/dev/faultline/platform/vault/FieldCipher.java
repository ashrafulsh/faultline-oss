package dev.faultline.platform.vault;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public final class FieldCipher {

  public record Place(UUID tenant, String table, String column, UUID row) {

    private byte[] bytes() {
      return String.join("|", tenant.toString(), table, column, row.toString())
          .getBytes(StandardCharsets.UTF_8);
    }
  }

  private static final String ALGORITHM = "AES/GCM/NoPadding";
  private static final int KEY_BYTES = 32;
  private static final int NONCE_BYTES = 12;
  private static final int TAG_BYTES = 16;
  private static final byte[] FINGERPRINT = "fingerprint|".getBytes(StandardCharsets.UTF_8);
  private static final Pattern HIDDEN =
      Pattern.compile("v([1-9][0-9]{0,8}):([A-Za-z0-9+/]+={0,2})");

  private final Map<Integer, SecretKey> keys;
  private final int newest;
  private final SecureRandom random = new SecureRandom();

  FieldCipher(Map<Integer, byte[]> keys, int newest) {
    this.keys =
        keys.entrySet().stream()
            .collect(Collectors.toMap(Map.Entry::getKey, key -> secretKey(key.getValue())));
    this.newest = newest;
    key(newest);
  }

  private static SecretKey secretKey(byte[] bytes) {
    if (bytes.length != KEY_BYTES) {
      throw new IllegalArgumentException("a key of the vault has 32 bytes");
    }
    return new SecretKeySpec(bytes, "AES");
  }

  public String encrypt(byte[] plain, Place place) {
    byte[] nonce = new byte[NONCE_BYTES];
    random.nextBytes(nonce);
    try {
      byte[] sealed = cipher(Cipher.ENCRYPT_MODE, newest, nonce, place).doFinal(plain);
      byte[] all = ByteBuffer.allocate(NONCE_BYTES + sealed.length).put(nonce).put(sealed).array();
      return newestPrefix() + Base64.getEncoder().encodeToString(all);
    } catch (GeneralSecurityException impossible) {
      throw new IllegalStateException("this value was not encrypted", impossible);
    }
  }

  public byte[] decrypt(String hidden, Place place) {
    Matcher parts = HIDDEN.matcher(hidden);
    if (!parts.matches()) {
      throw unreadable(place, null);
    }
    try {
      byte[] all = Base64.getDecoder().decode(parts.group(2));
      if (all.length < NONCE_BYTES + TAG_BYTES) {
        throw unreadable(place, null);
      }
      byte[] nonce = Arrays.copyOf(all, NONCE_BYTES);
      return cipher(Cipher.DECRYPT_MODE, Integer.parseInt(parts.group(1)), nonce, place)
          .doFinal(all, NONCE_BYTES, all.length - NONCE_BYTES);
    } catch (GeneralSecurityException | IllegalArgumentException wrong) {
      throw unreadable(place, wrong);
    }
  }

  public byte[] fingerprint(byte[] content) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(key(newest).getEncoded(), "HmacSHA256"));
      mac.update(FINGERPRINT);
      return mac.doFinal(content);
    } catch (GeneralSecurityException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  String newestPrefix() {
    return "v" + newest + ":";
  }

  void requireKey(int number) {
    key(number);
  }

  private Cipher cipher(int mode, int number, byte[] nonce, Place place)
      throws GeneralSecurityException {
    Cipher cipher = Cipher.getInstance(ALGORITHM);
    cipher.init(mode, key(number), new GCMParameterSpec(TAG_BYTES * Byte.SIZE, nonce));
    cipher.updateAAD(place.bytes());
    return cipher;
  }

  private SecretKey key(int number) {
    SecretKey key = keys.get(number);
    if (key == null) {
      throw new IllegalStateException("the vault needs the key file kek-" + number);
    }
    return key;
  }

  private static IllegalStateException unreadable(Place place, Exception cause) {
    return new IllegalStateException(
        "%s.%s of row %s cannot be decrypted".formatted(place.table(), place.column(), place.row()),
        cause);
  }
}
