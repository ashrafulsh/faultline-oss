package dev.faultline.simnet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.faultline.simnet.Element.Neighbour;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NetworkModelTest {

  @TempDir private Path one;
  @TempDir private Path other;

  @Test
  void f07T01_sameSeedGivesTheSameNetworkAndAnotherSeedAnother() throws Exception {
    String first = NetworkModel.read(Networks.made(one, Networks.SEED), "veldmark").fingerprint();
    String again = NetworkModel.read(Networks.made(other, Networks.SEED), "veldmark").fingerprint();
    String another = NetworkModel.read(Networks.made(other, "7"), "veldmark").fingerprint();

    assertThat(first).hasSize(64).isEqualTo(again).isNotEqualTo(another);
  }

  @Test
  void f07T02_engineIdCarriesTheNameOfTheElement() {
    assertThat(HexFormat.of().formatHex(EngineIds.of("NR-AGG-03")))
        .isEqualTo("80007ed9044e522d4147472d3033");
    assertThatThrownBy(() -> EngineIds.of("N".repeat(28))).hasMessageContaining("too long");
  }

  @Test
  void everyAgentHasItsOwnPortAndItsPorts() throws Exception {
    Networks.made(one, Networks.SEED);
    NetworkModel veldmark = NetworkModel.read(one, "veldmark");
    NetworkModel ostrel = NetworkModel.read(one, "ostrel");

    assertThat(veldmark.agents())
        .extracting(Element::agentPort)
        .containsExactlyInAnyOrderElementsOf(
            IntStream.rangeClosed(10_001, 10_200).boxed().toList());
    assertThat(ostrel.agents())
        .extracting(Element::agentPort)
        .containsExactlyInAnyOrderElementsOf(
            IntStream.rangeClosed(10_201, 10_220).boxed().toList());
    assertThat(veldmark.agents()).allSatisfy(agent -> assertThat(agent.ports()).isNotEmpty());
  }

  @Test
  void bothEndsOfAFibreNameEachOther() throws Exception {
    NetworkModel network = NetworkModel.read(Networks.made(one, Networks.SEED), "veldmark");

    assertThat(named(network, "NR-CORE-01").neighbours())
        .containsEntry(5, new Neighbour("NR-AGG-01", 1));
    assertThat(named(network, "NR-AGG-01").neighbours())
        .containsEntry(1, new Neighbour("NR-CORE-01", 5));
  }

  @Test
  void rowThatIsNotPlainIsRefused() throws IOException {
    Files.writeString(one.resolve("x.csv"), "dn,kind\n\"a,b\",INTERFACE\n");

    assertThatThrownBy(() -> NetworkModel.read(one, "x")).hasMessageContaining("not plain");
  }

  private static Element named(NetworkModel network, String name) {
    return network.agents().stream()
        .filter(agent -> agent.name().equals(name))
        .findFirst()
        .orElseThrow();
  }
}
