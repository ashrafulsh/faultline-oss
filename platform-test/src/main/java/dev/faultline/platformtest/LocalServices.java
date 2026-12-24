package dev.faultline.platformtest;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.lifecycle.Startables;

public abstract class LocalServices
    implements ApplicationContextInitializer<ConfigurableApplicationContext> {

  private final List<LocalService> needed;

  protected LocalServices(LocalService... needed) {
    this.needed = List.of(needed);
  }

  @Override
  public void initialize(ConfigurableApplicationContext context) {
    Startables.deepStart(needed.stream().map(LocalService::container)).join();
    Map<String, String> settings = new HashMap<>(TestIdentity.shared().settings());
    needed.forEach(service -> settings.putAll(service.settings()));
    TestPropertyValues.of(settings).applyTo(context);
  }
}
