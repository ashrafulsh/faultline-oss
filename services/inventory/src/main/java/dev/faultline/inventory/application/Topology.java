package dev.faultline.inventory.application;

import dev.faultline.inventory.application.GraphCache.AwayException;
import dev.faultline.inventory.domain.Graph;
import dev.faultline.inventory.domain.Graph.Direction;
import dev.faultline.inventory.domain.Node.Ref;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.web.Problems;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class Topology {

  private static final int DEEPEST = 8;
  private static final int DEEPEST_WITHOUT_CACHE = 4;
  private static final Duration PATIENCE = Duration.ofSeconds(10);

  private final GraphStore store;
  private final GraphCache cache;
  private final Map<String, CompletableFuture<Optional<Graph>>> running = new ConcurrentHashMap<>();

  Topology(GraphStore store, GraphCache cache) {
    this.store = store;
    this.cache = cache;
  }

  public Graph around(Ref from, Direction direction, int depth) {
    if (depth < 1 || depth > DEEPEST) {
      throw Problems.invalid("/depth", "depth must be between 1 and " + DEEPEST);
    }
    UUID tenant = TenantContext.current().orElseThrow();
    long version = store.version();
    Optional<Graph> graph;
    try {
      String key = key(tenant, from, direction, depth, version);
      Optional<Graph> known = cache.get(key);
      graph = known.isPresent() ? known : once(key, true, from, direction, depth, version);
    } catch (AwayException away) {
      int reach = Math.min(depth, DEEPEST_WITHOUT_CACHE);
      String key = key(tenant, from, direction, reach, version);
      graph = once(key, false, from, direction, reach, version);
    }
    return graph.orElseThrow(
        () ->
            Problems.refusal(
                HttpStatus.NOT_FOUND, "node-not-found", "There is nothing with this id."));
  }

  private Optional<Graph> once(
      String key, boolean isKept, Ref from, Direction direction, int depth, long version) {
    CompletableFuture<Optional<Graph>> mine = new CompletableFuture<>();
    CompletableFuture<Optional<Graph>> other = running.putIfAbsent(key, mine);
    if (other != null) {
      return resultOf(other);
    }
    try {
      Optional<Graph> graph = isKept ? cached(key) : Optional.empty();
      if (graph.isEmpty()) {
        graph = store.walk(from, direction, depth, version);
        if (isKept) {
          graph.ifPresent(made -> cache.put(key, made));
        }
      }
      mine.complete(graph);
      return graph;
    } catch (RuntimeException failed) {
      mine.completeExceptionally(failed);
      throw failed;
    } finally {
      running.remove(key, mine);
    }
  }

  private Optional<Graph> cached(String key) {
    try {
      return cache.get(key);
    } catch (AwayException away) {
      return Optional.empty();
    }
  }

  private static Optional<Graph> resultOf(CompletableFuture<Optional<Graph>> other) {
    try {
      return other.copy().orTimeout(PATIENCE.toSeconds(), TimeUnit.SECONDS).join();
    } catch (CompletionException failed) {
      if (failed.getCause() instanceof RuntimeException cause) {
        throw cause;
      }
      throw new QueryTimeoutException("the same question of somebody else took too long", failed);
    }
  }

  private static String key(UUID tenant, Ref from, Direction direction, int depth, long version) {
    return String.join(
        ":",
        List.of(
            "fl",
            tenant.toString(),
            "inv",
            "graph",
            from.type().name().toLowerCase(Locale.ROOT) + "-" + from.id(),
            direction.word(),
            Integer.toString(depth),
            Long.toString(version)));
  }
}
