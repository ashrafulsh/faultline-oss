package dev.faultline.intake.domain;

import dev.faultline.intake.domain.Binding.Generation;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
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
        .filter(binding -> binding.generation() == Generation.CURRENT)
        .map(Binding::value)
        .findFirst()
        .orElse(null);
  }

  public Optional<Binding> vesUser() {
    return bindings.stream()
        .filter(binding -> binding.scheme() == Binding.Scheme.VES_USER)
        .findFirst();
  }

  public Optional<Binding> signer(Generation generation) {
    return bindings.stream()
        .filter(binding -> binding.isSigned() && binding.generation() == generation)
        .findFirst();
  }
}
