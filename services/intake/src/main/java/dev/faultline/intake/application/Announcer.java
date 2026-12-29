package dev.faultline.intake.application;

import dev.faultline.intake.domain.SourceEvent;
import java.util.List;

public interface Announcer {

  List<SourceEvent> announce(List<SourceEvent> events);
}
