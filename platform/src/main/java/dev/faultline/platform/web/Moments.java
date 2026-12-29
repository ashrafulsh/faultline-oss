package dev.faultline.platform.web;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.format.AnnotationFormatterFactory;
import org.springframework.format.FormatterRegistry;
import org.springframework.format.Parser;
import org.springframework.format.Printer;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

final class Moments implements AnnotationFormatterFactory<DateTimeFormat>, WebMvcConfigurer {

  private static final Pattern WITH_OFFSET =
      Pattern.compile("(.+)([+-])([01][0-9]|2[0-3]):([0-5][0-9])");

  @Override
  public void addFormatters(FormatterRegistry registry) {
    registry.addFormatterForFieldAnnotation(this);
  }

  @Override
  public Set<Class<?>> getFieldTypes() {
    return Set.of(Instant.class);
  }

  @Override
  public Printer<?> getPrinter(DateTimeFormat annotation, Class<?> type) {
    return (moment, locale) -> moment.toString();
  }

  @Override
  public Parser<?> getParser(DateTimeFormat annotation, Class<?> type) {
    return (text, locale) -> parse(text);
  }

  static Instant parse(String text) {
    Matcher parts = WITH_OFFSET.matcher(text);
    if (!parts.matches()) {
      return Instant.parse(text);
    }
    Duration offset =
        Duration.ofHours(Long.parseLong(parts.group(3)))
            .plusMinutes(Long.parseLong(parts.group(4)));
    Instant local = LocalDateTime.parse(parts.group(1)).toInstant(ZoneOffset.UTC);
    return parts.group(2).equals("+") ? local.minus(offset) : local.plus(offset);
  }
}
