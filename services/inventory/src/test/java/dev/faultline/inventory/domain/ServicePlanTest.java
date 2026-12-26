package dev.faultline.inventory.domain;

import static dev.faultline.inventory.domain.ServiceState.ACTIVE;
import static dev.faultline.inventory.domain.ServiceState.DESIGNED;
import static dev.faultline.inventory.domain.ServiceState.SUSPENDED;
import static dev.faultline.inventory.domain.ServiceState.TERMINATED;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ServicePlanTest {

  @Test
  void whatIsMissingIsNamed() {
    assertThat(new ServicePlan(null, null, null, null, null, null).faults())
        .containsOnlyKeys("name", "code", "kind", "criticality", "state");
  }

  @ParameterizedTest
  @ValueSource(strings = {"AB", "vld-1", "-VLD", "VLD 1", "VLD_1"})
  void codeThatIsNoneIsRefused(String code) {
    assertThat(plan("Line", code, null).faults()).containsOnlyKeys("code");
  }

  @Test
  void textsAreOneLineOfAtMost120Characters() {
    assertThat(plan("a".repeat(120), "VLD-1", "b".repeat(120)).faults()).isEmpty();
    assertThat(plan("a".repeat(121), "V".repeat(41), "b".repeat(121)).faults())
        .containsOnlyKeys("name", "code", "customerRef");
    assertThat(plan("a\nb", "VLD-1", "c\td").faults()).containsOnlyKeys("name", "customerRef");
    assertThat(plan(" ", "VLD-1", " "))
        .satisfies(
            blank -> {
              assertThat(blank.faults()).containsOnlyKeys("name");
              assertThat(blank.customerRef()).isNull();
            });
  }

  @Test
  void stepsBetweenStates() {
    assertThat(next(DESIGNED)).containsExactly(ACTIVE, TERMINATED);
    assertThat(next(ACTIVE)).containsExactly(SUSPENDED, TERMINATED);
    assertThat(next(SUSPENDED)).containsExactly(ACTIVE, TERMINATED);
    assertThat(next(TERMINATED)).isEmpty();
    assertThat(Arrays.stream(ServiceState.values()).filter(ServiceState::mayGo))
        .containsExactly(DESIGNED, TERMINATED);
  }

  private static List<ServiceState> next(ServiceState state) {
    return Arrays.stream(ServiceState.values()).filter(state::mayBecome).toList();
  }

  private static ServicePlan plan(String name, String code, String customer) {
    return new ServicePlan(
        name, code, ServiceKind.CUSTOMER, Criticality.NORMAL, DESIGNED, customer);
  }
}
