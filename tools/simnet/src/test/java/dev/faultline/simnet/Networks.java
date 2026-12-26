package dev.faultline.simnet;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.platformtest.PinnedImages;
import java.io.IOException;
import java.net.DatagramSocket;
import java.nio.file.Path;
import java.util.concurrent.ThreadLocalRandom;

final class Networks {

  static final String SEED = "20270101";

  private Networks() {}

  static Path made(Path folder, String seed) throws IOException, InterruptedException {
    String script = PinnedImages.REPOSITORY.resolve("scripts/demo_network.py").toString();
    Process made = new ProcessBuilder(script, "files", folder.toString(), seed).inheritIO().start();
    assertThat(made.waitFor()).isZero();
    return folder;
  }

  static int freePort() {
    while (true) {
      int port = ThreadLocalRandom.current().nextInt(22_000, 32_000);
      try (DatagramSocket taken = new DatagramSocket(port)) {
        return taken.getLocalPort();
      } catch (IOException inUse) {
        Thread.onSpinWait();
      }
    }
  }
}
