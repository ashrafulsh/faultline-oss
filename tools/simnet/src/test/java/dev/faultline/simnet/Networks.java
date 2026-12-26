package dev.faultline.simnet;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.platformtest.PinnedImages;
import java.io.IOException;
import java.nio.file.Path;

final class Networks {

  static final String SEED = "20270101";

  private Networks() {}

  static Path made(Path folder, String seed) throws IOException, InterruptedException {
    String script = PinnedImages.REPOSITORY.resolve("scripts/demo_network.py").toString();
    Process made =
        new ProcessBuilder("python3", script, "files", folder.toString(), seed).inheritIO().start();
    assertThat(made.waitFor()).isZero();
    return folder;
  }
}
