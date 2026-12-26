package dev.faultline.simnet;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class FlowTest {

  private static final long END_OF_32 = 1L << 32;

  @Test
  void anotherSpeedGoesOnFromWhereTheCounterStands() {
    Flow flow = new Flow(1_000, 10);
    flow.run(50, 100);

    assertThat(flow.at(100)).isEqualTo(2_000);
    assertThat(flow.at(110)).isEqualTo(2_500);
  }

  @Test
  void counterPassesItsEndWithinTheTimeAndNotAtOnce() {
    Flow flow = new Flow(3 * END_OF_32 + 7, 1);
    flow.endWithin(300, 0);

    assertThat(flow.at(0)).isEqualTo(3 * END_OF_32 + 7);
    assertThat(flow.at(299)).isLessThan(4 * END_OF_32);
    assertThat(flow.at(300)).isGreaterThanOrEqualTo(4 * END_OF_32);
  }

  @Test
  void resetCounterBeginsAtZeroAndGoesOn() {
    Flow flow = new Flow(1_000, 10);
    flow.reset(100);

    assertThat(flow.at(100)).isZero();
    assertThat(flow.at(103)).isEqualTo(30);
  }
}
