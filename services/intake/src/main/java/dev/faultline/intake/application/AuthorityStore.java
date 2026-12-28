package dev.faultline.intake.application;

import dev.faultline.intake.domain.TenantAuthority;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AuthorityStore {

  List<TenantAuthority> all();

  Optional<TenantAuthority> lock(UUID id);

  Optional<TenantAuthority> use(UUID id);

  void add(UUID tenant, TenantAuthority authority);

  void prove(TenantAuthority proven);

  void remove(TenantAuthority removed);
}
