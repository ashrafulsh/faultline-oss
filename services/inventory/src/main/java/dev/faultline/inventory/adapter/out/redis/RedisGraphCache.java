package dev.faultline.inventory.adapter.out.redis;

import dev.faultline.inventory.application.GraphCache;
import dev.faultline.inventory.domain.Graph;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Component
class RedisGraphCache implements GraphCache {

  private static final Logger LOG = LoggerFactory.getLogger(RedisGraphCache.class);
  private static final int SHORTEST_LIFE = 270;
  private static final int LONGEST_LIFE = 300;

  private final StringRedisTemplate redis;
  private final JsonMapper json;
  private final Counter hits;
  private final Counter misses;
  private final Counter away;

  RedisGraphCache(StringRedisTemplate redis, JsonMapper json, MeterRegistry metrics) {
    this.redis = redis;
    this.json = json;
    hits = counter(metrics, "hit");
    misses = counter(metrics, "miss");
    away = counter(metrics, "away");
  }

  private static Counter counter(MeterRegistry metrics, String result) {
    return Counter.builder("faultline.cache.requests")
        .tag("cache", "graph")
        .tag("result", result)
        .register(metrics);
  }

  @Override
  public Optional<Graph> get(String key) throws AwayException {
    try {
      byte[] stored =
          redis.execute(
              (RedisCallback<byte[]>) connection -> connection.stringCommands().get(bytes(key)));
      Optional<Graph> graph = stored == null ? Optional.empty() : Optional.of(unpacked(stored));
      (graph.isPresent() ? hits : misses).increment();
      return graph;
    } catch (DataAccessException notNow) {
      away.increment();
      throw new AwayException(notNow);
    } catch (IOException | JacksonException unreadable) {
      misses.increment();
      LOG.warn("a stored graph cannot be read and is made again: {}", unreadable.toString());
      return Optional.empty();
    }
  }

  @Override
  public void put(String key, Graph graph) {
    byte[] packed = packed(graph);
    int life = ThreadLocalRandom.current().nextInt(SHORTEST_LIFE, LONGEST_LIFE + 1);
    try {
      redis.execute(
          (RedisCallback<Boolean>)
              connection -> connection.stringCommands().setEx(bytes(key), life, packed));
    } catch (DataAccessException notNow) {
      LOG.warn("a graph is not stored: {}", notNow.toString());
    }
  }

  private byte[] packed(Graph graph) {
    ByteArrayOutputStream packed = new ByteArrayOutputStream();
    try (OutputStream into = new GZIPOutputStream(packed)) {
      into.write(json.writeValueAsBytes(graph));
    } catch (IOException impossible) {
      throw new UncheckedIOException(impossible);
    }
    return packed.toByteArray();
  }

  private Graph unpacked(byte[] stored) throws IOException {
    try (InputStream from = new GZIPInputStream(new ByteArrayInputStream(stored))) {
      return json.readValue(from, Graph.class);
    }
  }

  private static byte[] bytes(String key) {
    return key.getBytes(StandardCharsets.UTF_8);
  }
}
