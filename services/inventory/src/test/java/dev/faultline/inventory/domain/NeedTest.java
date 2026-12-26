package dev.faultline.inventory.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.inventory.domain.Node.Ref;
import dev.faultline.inventory.domain.Node.Type;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class NeedTest {

  private static final Ref SERVICE = new Ref(Type.SERVICE, UUID.randomUUID());
  private static final Ref ELEMENT = new Ref(Type.RESOURCE, UUID.randomUUID());

  @ParameterizedTest
  @ValueSource(ints = {-1, 0, 8})
  void f06T01_soManyOfSevenCannotBeNeeded(int minUp) {
    assertThat(Need.faults(SERVICE, List.of(new Need("radio", minUp, elements(7)))))
        .containsOnlyKeys("groups/0/minUp");
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 4, 7})
  void f06T01_oneToAllOfSevenCanBeNeeded(int minUp) {
    assertThat(Need.faults(SERVICE, List.of(new Need("radio", minUp, elements(7))))).isEmpty();
  }

  @Test
  void groupsHaveDifferentNamesAndNoProviderTwice() {
    Ref one = elements(1).getFirst();
    List<Need> needs = List.of(new Need("a", 1, List.of(one)), new Need(" a ", 1, List.of(one)));

    assertThat(Need.faults(SERVICE, needs))
        .containsOnlyKeys("groups/1/name", "groups/1/providers/0");
  }

  @Test
  void nothingDependsOnItselfAndNoResourceOnAService() {
    assertThat(Need.faults(ELEMENT, List.of(new Need("a", 1, List.of(ELEMENT, SERVICE)))))
        .containsOnlyKeys("groups/0/providers/0", "groups/0/providers/1");
    assertThat(Need.faults(SERVICE, List.of(new Need("a", 1, List.of(SERVICE)))))
        .containsOnlyKeys("groups/0/providers/0");
  }

  @Test
  void sizesHaveLimits() {
    assertThat(Need.faults(SERVICE, List.of(new Need("a", 1, elements(100))))).isEmpty();
    assertThat(Need.faults(SERVICE, List.of(new Need("a", 1, elements(101)))))
        .containsOnlyKeys("groups/0/providers");
    assertThat(Need.faults(SERVICE, List.of(new Need("a", 1, List.of()))))
        .containsOnlyKeys("groups/0/providers");
    assertThat(Need.faults(SERVICE, List.of(new Need("b".repeat(81), 1, elements(1)))))
        .containsOnlyKeys("groups/0/name");
    assertThat(Need.faults(SERVICE, groups(20))).isEmpty();
    assertThat(Need.faults(SERVICE, groups(21))).containsOnlyKeys("groups");
  }

  private static List<Need> groups(int count) {
    return IntStream.range(0, count).mapToObj(n -> new Need("g" + n, 1, elements(1))).toList();
  }

  private static List<Ref> elements(int count) {
    return IntStream.range(0, count)
        .mapToObj(number -> new Ref(Type.RESOURCE, UUID.randomUUID()))
        .toList();
  }
}
