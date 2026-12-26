package dev.faultline.inventory.application;

import dev.faultline.inventory.domain.Graph;
import dev.faultline.inventory.domain.Graph.Direction;
import dev.faultline.inventory.domain.Node.Ref;
import java.util.Optional;

public interface GraphStore {

  long version();

  Optional<Graph> walk(Ref from, Direction direction, int depth, long version);
}
