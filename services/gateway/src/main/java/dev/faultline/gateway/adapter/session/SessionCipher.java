package dev.faultline.gateway.adapter.session;

import org.jspecify.annotations.Nullable;
import org.springframework.data.redis.serializer.JdkSerializationRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.SerializationException;
import org.springframework.security.crypto.encrypt.AesGcmBytesEncryptor;
import org.springframework.security.crypto.encrypt.BytesEncryptor;

final class SessionCipher implements RedisSerializer<Object> {

  private static final String SALT = "666175746c696e652d73657373696f6e";

  private final RedisSerializer<Object> plain;
  private final BytesEncryptor cipher;

  SessionCipher(String key, ClassLoader loader) {
    plain = new JdkSerializationRedisSerializer(loader);
    cipher = AesGcmBytesEncryptor.withPassword(key, SALT).build();
  }

  @Override
  public byte[] serialize(@Nullable Object value) {
    return value == null ? new byte[0] : cipher.encrypt(plain.serialize(value));
  }

  @Override
  public @Nullable Object deserialize(byte @Nullable [] stored) {
    if (stored == null || stored.length == 0) {
      return null;
    }
    try {
      return plain.deserialize(cipher.decrypt(stored));
    } catch (IllegalStateException
        | IllegalArgumentException
        | IndexOutOfBoundsException unreadable) {
      throw new SerializationException("a session value cannot be read", unreadable);
    }
  }
}
