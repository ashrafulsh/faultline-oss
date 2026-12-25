package dev.faultline.platform.audit;

import dev.faultline.platform.telemetry.Redaction;
import java.util.List;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.cfg.MapperConfig;
import tools.jackson.databind.introspect.Annotated;
import tools.jackson.databind.introspect.JacksonAnnotationIntrospector;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.ser.std.StdSerializer;

final class Masks {

  private static final String MASK = "***";
  private static final JsonMapper JSON =
      JsonMapper.builder().annotationIntrospector(new MarkedFields()).build();

  private Masks() {}

  static @Nullable String json(@Nullable Object state) {
    if (state == null) {
      return null;
    }
    JsonNode tree = JSON.valueToTree(state);
    mask(tree);
    return JSON.writeValueAsString(tree);
  }

  private static void mask(JsonNode node) {
    if (node instanceof ObjectNode fields) {
      List.copyOf(fields.propertyNames()).stream()
          .filter(name -> Redaction.isSecret(name) && !fields.get(name).isNull())
          .forEach(name -> fields.put(name, MASK));
    }
    node.forEach(Masks::mask);
  }

  private static final class MarkedFields extends JacksonAnnotationIntrospector {

    private static final long serialVersionUID = 1;

    @Override
    public @Nullable Object findSerializer(MapperConfig<?> config, Annotated member) {
      return member.hasAnnotation(Sensitive.class)
          ? new Masked()
          : super.findSerializer(config, member);
    }
  }

  private static final class Masked extends StdSerializer<Object> {

    Masked() {
      super(Object.class);
    }

    @Override
    public void serialize(Object value, JsonGenerator output, SerializationContext context) {
      output.writeString(MASK);
    }
  }
}
