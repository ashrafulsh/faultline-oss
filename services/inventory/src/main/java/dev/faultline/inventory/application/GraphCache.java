package dev.faultline.inventory.application;

import dev.faultline.inventory.domain.Graph;
import java.util.Optional;

public interface GraphCache {

  final class AwayException extends Exception {

    private static final long serialVersionUID = 1L;

    public AwayException(Throwable cause) {
      super(cause);
    }
  }

  Optional<Graph> get(String key) throws AwayException;

  void put(String key, Graph graph);
}
