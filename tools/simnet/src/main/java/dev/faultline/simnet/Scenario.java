package dev.faultline.simnet;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonFormat;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.dataformat.yaml.YAMLMapper;

record Scenario(String story, List<Truth> truth, List<Step> steps) {

  private static final YAMLMapper MAPPER =
      YAMLMapper.builder()
          .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
          .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
          .build();

  record Truth(String root, String alarm, List<String> members, List<String> notMembers) {

    Truth {
      members = orNone(members);
      notMembers = orNone(notMembers);
    }
  }

  record Step(
      String at,
      @JsonAlias("elements") @JsonFormat(with = JsonFormat.Feature.ACCEPT_SINGLE_VALUE_AS_ARRAY)
          List<String> element,
      String emit,
      String code,
      String severity,
      String resource,
      String text,
      Integer port,
      Integer ports,
      Integer percent,
      String clearAfter,
      Integer clearedShare,
      Repeat repeat,
      Late late,
      Integer loss,
      Integer duplicate,
      String clockOffset) {

    Step {
      Objects.requireNonNull(at, "a step needs at");
      Objects.requireNonNull(emit, "a step needs emit");
      element = orNone(element);
    }

    Kind kind() {
      return Kind.valueOf(emit.replaceAll("([a-z])([A-Z])", "$1_$2").toUpperCase(Locale.ROOT));
    }
  }

  record Repeat(int times, String over) {}

  record Late(int share, String from, String to) {}

  Scenario {
    truth = orNone(truth);
    steps = orNone(steps);
  }

  static Scenario read(Path file) throws IOException {
    return read(file, Scenario.class);
  }

  static <T> T read(Path file, Class<T> type) throws IOException {
    try (InputStream yaml = Files.newInputStream(file)) {
      return MAPPER.readValue(yaml, type);
    }
  }

  static Scenario byHand(String step) {
    return new Scenario("by hand", null, List.of(MAPPER.readValue(step, Step.class)));
  }

  private static <T> List<T> orNone(List<T> list) {
    return list == null ? List.of() : List.copyOf(list);
  }
}
