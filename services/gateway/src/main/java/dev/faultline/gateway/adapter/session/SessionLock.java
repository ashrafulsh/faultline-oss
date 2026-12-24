package dev.faultline.gateway.adapter.session;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.locks.LockSupport;
import org.jspecify.annotations.Nullable;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

@Component
class SessionLock {

  private static final Duration LONGEST = Duration.ofSeconds(15);
  private static final Duration BETWEEN_TRIES = Duration.ofMillis(50);
  private static final RedisScript<Long> FREE_OWN =
      RedisScript.of(
          "return redis.call('get', KEYS[1]) == ARGV[1] and redis.call('del', KEYS[1]) or 0",
          Long.class);

  private final StringRedisTemplate redis;

  SessionLock(StringRedisTemplate redis) {
    this.redis = redis;
  }

  @Nullable UUID tryNow(String session) {
    UUID key = UUID.randomUUID();
    return Boolean.TRUE.equals(
            redis.opsForValue().setIfAbsent(name(session), key.toString(), LONGEST))
        ? key
        : null;
  }

  @Nullable UUID waitFor(String session) {
    for (Duration waited = Duration.ZERO;
        waited.compareTo(LONGEST) < 0;
        waited = waited.plus(BETWEEN_TRIES)) {
      UUID key = tryNow(session);
      if (key != null) {
        return key;
      }
      LockSupport.parkNanos(BETWEEN_TRIES.toNanos());
    }
    return null;
  }

  void free(String session, UUID key) {
    redis.execute(FREE_OWN, List.of(name(session)), key.toString());
  }

  private static String name(String session) {
    return "fl:sess:lock:" + session;
  }
}
