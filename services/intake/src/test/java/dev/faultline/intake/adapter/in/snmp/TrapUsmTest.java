package dev.faultline.intake.adapter.in.snmp;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.intake.domain.EngineClock;
import dev.faultline.intake.domain.EngineId;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.snmp4j.security.UsmTimeEntry;
import org.snmp4j.smi.OctetString;

class TrapUsmTest {

  @Test
  void clockThatADeviceSetBelowZeroIsStoredAsZero() {
    EngineId engine = new EngineId("80007ed90501");
    TrapUsm usm = new TrapUsm(Clock.systemUTC());
    usm.getTimeTable().addEntry(new UsmTimeEntry(new OctetString(engine.bytes()), 1, -500));

    EngineClock clock = usm.of(engine).orElseThrow();

    assertThat(clock.boots()).isEqualTo(1);
    assertThat(clock.seconds()).isZero();
    assertThat(clock.latest()).isZero();
  }
}
