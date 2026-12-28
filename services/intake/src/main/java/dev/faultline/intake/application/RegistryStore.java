package dev.faultline.intake.application;

import dev.faultline.intake.domain.AddressRange;
import dev.faultline.intake.domain.Anchors.Anchor;
import dev.faultline.intake.domain.EngineClock;
import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.LocalKeys;
import dev.faultline.intake.domain.Login;
import dev.faultline.intake.domain.Passphrases;
import dev.faultline.intake.domain.Sender;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.intake.domain.SyslogSource;
import dev.faultline.intake.domain.VesLogin;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

public interface RegistryStore {

  record Engine(
      Sender sender,
      SourceChannel channel,
      EngineId engine,
      Instant ownedSince,
      @Nullable EngineClock clock,
      UUID profile,
      int profileVersion,
      Login login,
      @Nullable LocalKeys keys,
      @Nullable Passphrases passphrases) {}

  record Found(
      List<Engine> engines,
      Map<String, Sender> communities,
      Map<String, SyslogSource> syslog,
      Map<String, SyslogSource> certificates,
      Map<String, VesLogin> ves,
      List<Anchor> authorities,
      Map<UUID, List<AddressRange>> ranges) {}

  record Overdue(UUID tenant, UUID profile, int sources, List<String> names) {}

  record Ending(UUID tenant, String authority, Instant notAfter) {}

  Found load(EngineId own);

  List<Overdue> overdue(Instant now);

  List<Ending> ending(Instant before);
}
