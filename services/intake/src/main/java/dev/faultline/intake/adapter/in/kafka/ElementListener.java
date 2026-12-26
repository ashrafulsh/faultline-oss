package dev.faultline.intake.adapter.in.kafka;

import dev.faultline.intake.application.SourceStore.Element;
import dev.faultline.intake.application.Sources;
import dev.faultline.platform.messaging.EventConsumer;
import dev.faultline.platform.messaging.Message;
import dev.faultline.platform.messaging.MessageRefused;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

@Component
class ElementListener implements EventConsumer {

  private static final String ELEMENT = "MANAGED_ELEMENT";

  private final Sources sources;

  ElementListener(Sources sources) {
    this.sources = sources;
  }

  record Management(String address, Integer port) {}

  record Resource(
      @Nullable UUID resourceId,
      @Nullable String kind,
      @Nullable String name,
      @Nullable String lifecycle,
      @Nullable Management management,
      @Nullable Integer version) {

    Element element() {
      if (resourceId == null || name == null || lifecycle == null || version == null) {
        throw new MessageRefused("incomplete", null);
      }
      return new Element(
          resourceId,
          name,
          management == null ? null : management.address(),
          management == null ? null : management.port(),
          lifecycle,
          version);
    }
  }

  @Override
  public String group() {
    return "intake-sources";
  }

  @Override
  public String topic() {
    return "inventory.resource-changed.v1";
  }

  @Override
  public boolean skipsEmptyRecords() {
    return true;
  }

  @Override
  public void handle(List<Message> messages) {
    sources.learn(
        messages.stream()
            .map(message -> message.as(Resource.class))
            .filter(resource -> ELEMENT.equals(resource.kind()))
            .map(Resource::element)
            .toList());
  }
}
