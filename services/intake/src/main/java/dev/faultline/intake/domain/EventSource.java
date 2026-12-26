package dev.faultline.intake.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record EventSource(
    UUID id,
    SourcePlan plan,
    Trust trust,
    List<Binding> bindings,
    int version,
    Instant createdAt,
    Instant updatedAt) {

  public EventSource {
    bindings = List.copyOf(bindings);
  }

  public String informUser() {
    return bindings.stream()
        .filter(binding -> binding.scheme() == Binding.Scheme.INFORM_USER)
        .map(Binding::value)
        .findFirst()
        .orElse(null);
  }
}
