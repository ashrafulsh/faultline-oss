package dev.faultline.platform.tenancy;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.ClassPathResource;
import org.yaml.snakeyaml.Yaml;

public final class SettingRules {

  public enum Type {
    BOOLEAN,
    INTEGER
  }

  public record Setting(
      String key,
      Type type,
      Object standard,
      @Nullable Integer minimum,
      @Nullable Integer maximum,
      @Nullable String unit,
      String title,
      String help) {

    private @Nullable String fault(@Nullable Object value) {
      if (type == Type.BOOLEAN) {
        return value instanceof Boolean ? null : "must be true or false";
      }
      return value instanceof Integer number && number >= minimum && number <= maximum
          ? null
          : "must be a whole number between %,d and %,d".formatted(minimum, maximum);
    }
  }

  private static final List<Setting> ALL = read();
  private static final Map<String, Setting> BY_KEY =
      ALL.stream().collect(Collectors.toUnmodifiableMap(Setting::key, setting -> setting));

  private SettingRules() {}

  public static List<Setting> all() {
    return ALL;
  }

  static Object standardOf(String key) {
    return Objects.requireNonNull(BY_KEY.get(key)).standard();
  }

  public static Map<String, String> faults(Map<String, Object> values) {
    Map<String, String> faults = new LinkedHashMap<>();
    values.forEach(
        (key, value) -> {
          Setting setting = BY_KEY.get(key);
          String fault = setting == null ? "is no known setting" : setting.fault(value);
          if (fault != null) {
            faults.put(key, fault);
          }
        });
    return faults;
  }

  public static Map<String, Object> withoutDefaults(Map<String, Object> values) {
    Map<String, Object> chosen = new LinkedHashMap<>(values);
    ALL.forEach(setting -> chosen.remove(setting.key(), setting.standard()));
    return chosen;
  }

  public static Map<String, Object> withDefaults(Map<String, Object> values) {
    Map<String, Object> all = new LinkedHashMap<>();
    ALL.forEach(setting -> all.put(setting.key(), setting.standard()));
    all.putAll(values);
    return all;
  }

  private static List<Setting> read() {
    try (InputStream file = new ClassPathResource("tenant-settings.yaml").getInputStream()) {
      Map<String, List<Map<String, Object>>> content = new Yaml().load(file);
      return content.get("settings").stream().map(SettingRules::setting).toList();
    } catch (IOException missing) {
      throw new UncheckedIOException(missing);
    }
  }

  private static Setting setting(Map<String, Object> entry) {
    return new Setting(
        text(entry, "key"),
        Type.valueOf(text(entry, "type").toUpperCase(Locale.ROOT)),
        Objects.requireNonNull(entry.get("default")),
        (Integer) entry.get("minimum"),
        (Integer) entry.get("maximum"),
        (String) entry.get("unit"),
        text(entry, "title"),
        text(entry, "help"));
  }

  private static String text(Map<String, Object> entry, String name) {
    return (String) Objects.requireNonNull(entry.get(name));
  }
}
