package dev.faultline.fault.application;

import dev.faultline.fault.domain.SliceEvent;
import java.util.Collection;
import java.util.List;

public interface SliceEvents {

  void add(Collection<SliceEvent> events);

  List<SliceEvent> newest(int limit);
}
