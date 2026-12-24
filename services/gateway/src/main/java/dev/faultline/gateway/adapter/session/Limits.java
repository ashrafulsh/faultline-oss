package dev.faultline.gateway.adapter.session;

import java.time.Duration;
import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

@Component
class Limits {

  private static final int REQUESTS_PER_SECOND = 20;
  private static final int BURST = 60;
  private static final RedisScript<Long> TAKE =
      RedisScript.of(
          """
          local rate, most = tonumber(ARGV[1]), tonumber(ARGV[2])
          local clock = redis.call('time')
          local now = clock[1] * 1000 + math.floor(clock[2] / 1000)
          local kept = redis.call('hmget', KEYS[1], 'left', 'at')
          local left = math.min(most, (tonumber(kept[1]) or most) + (now - (tonumber(kept[2]) or now)) * rate)
          if left < 1 then
            return math.ceil((1 - left) / rate)
          end
          redis.call('hset', KEYS[1], 'left', left - 1, 'at', now)
          redis.call('pexpire', KEYS[1], math.ceil(most / rate))
          return 0
          """,
          Long.class);

  private final StringRedisTemplate redis;
  private final int loginsPerMinute;

  Limits(StringRedisTemplate redis, GatewaySettings settings) {
    this.redis = redis;
    loginsPerMinute = settings.loginsPerMinute();
  }

  Duration request(String session) {
    return take("request:" + session, REQUESTS_PER_SECOND / 1000.0, BURST);
  }

  Duration login(String address) {
    return take("login:" + address, loginsPerMinute / 60_000.0, loginsPerMinute);
  }

  private Duration take(String who, double perMillisecond, int most) {
    return Duration.ofMillis(
        redis.execute(
            TAKE,
            List.of("fl:rl:" + who),
            Double.toString(perMillisecond),
            Integer.toString(most)));
  }
}
