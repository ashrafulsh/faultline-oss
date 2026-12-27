package dev.faultline.intake.domain;

import dev.faultline.intake.domain.Syslog.Parse;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.MonthDay;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

public final class SyslogLine {

  private static final int LARGEST_PRIORITY = 191;
  private static final int USER_NOTICE = 13;
  private static final int SEVERITIES = 8;
  private static final Instant EARLIEST = Instant.parse("0001-01-01T00:00:00Z");
  private static final Instant LATEST = Instant.parse("9999-12-31T23:59:59Z");
  private static final Pattern PRIORITY = Pattern.compile("<(\\d{1,3})>");
  private static final String VERSION = "1 ";
  private static final String BYTE_ORDER_MARK = "\uFEFF";
  private static final Pattern EXACT =
      Pattern.compile(
          "\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d(?:\\.\\d{1,9})?(?:Z|[+-]\\d\\d:\\d\\d)");
  private static final List<String> MONTHS =
      List.of("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec");
  private static final Pattern HEADER =
      Pattern.compile("([A-Z][a-z]{2}) {1,2}(\\d{1,2}) (\\d\\d:\\d\\d:\\d\\d) (\\S+) ?");
  private static final Pattern TAG =
      Pattern.compile("([A-Za-z%/_][^\\s:\\[\\]]{0,47})(?:\\[([^\\]\\s]{1,128})\\])?:(?: |$)");

  private final Syslog content;
  private final Instant exact;
  private final MonthDay day;
  private final LocalTime hour;

  private SyslogLine(Syslog content, Instant exact, MonthDay day, LocalTime hour) {
    this.content = content;
    this.exact = exact;
    this.day = day;
    this.hour = hour;
  }

  public static SyslogLine parse(String line) {
    Matcher priority = PRIORITY.matcher(line);
    boolean isMarked = priority.lookingAt();
    int code = isMarked ? Integer.parseInt(priority.group(1)) : LARGEST_PRIORITY + 1;
    boolean isGood = code <= LARGEST_PRIORITY;
    int number = isGood ? code : USER_NOTICE;
    String rest = isMarked ? line.substring(priority.end()) : line;
    return isMarked && rest.startsWith(VERSION)
        ? modern(number, isGood, rest.substring(VERSION.length()))
        : old(number, isGood, rest);
  }

  public Syslog content() {
    return content;
  }

  public Instant time(Instant receivedAt, ZoneId zone) {
    if (day == null) {
      return exact;
    }
    int year = receivedAt.atZone(zone).getYear();
    return IntStream.rangeClosed(year - 1, year + 1)
        .filter(day::isValidYear)
        .mapToObj(near -> day.atYear(near).atTime(hour).atZone(zone).toInstant())
        .min(Comparator.comparing(time -> Duration.between(time, receivedAt).abs()))
        .orElse(null);
  }

  private static SyslogLine modern(int priority, boolean isGood, String rest) {
    SyslogScanner in = new SyslogScanner(rest);
    String stamp = in.word();
    String host = in.word();
    String app = in.word();
    String procId = in.word();
    String msgId = in.word();
    Map<String, Map<String, String>> structured = in.structured();
    Instant time = exact(stamp);
    boolean isWhole = structured != null && (stamp == null || time != null);
    String text = isWhole ? in.rest() : rest;
    return new SyslogLine(
        new Syslog(
            priority / SEVERITIES,
            priority % SEVERITIES,
            host,
            app,
            procId,
            msgId,
            structured == null ? Map.of() : structured,
            isWhole && text.startsWith(BYTE_ORDER_MARK) ? text.substring(1) : text,
            isGood && isWhole ? Parse.FULL : Parse.PARTIAL),
        time,
        null,
        null);
  }

  private static SyslogLine old(int priority, boolean isGood, String rest) {
    Matcher header = HEADER.matcher(rest);
    boolean hasHeader = header.lookingAt() && MONTHS.contains(header.group(1));
    String message = hasHeader ? rest.substring(header.end()) : rest;
    Matcher tag = TAG.matcher(message);
    boolean hasTag = hasHeader && tag.lookingAt();
    MonthDay day = null;
    LocalTime hour = null;
    if (hasHeader) {
      try {
        hour = LocalTime.parse(header.group(3));
        day = MonthDay.of(MONTHS.indexOf(header.group(1)) + 1, Integer.parseInt(header.group(2)));
      } catch (DateTimeException noTime) {
        day = null;
      }
    }
    String text = hasTag ? message.substring(tag.end()) : message;
    return new SyslogLine(
        new Syslog(
            priority / SEVERITIES,
            priority % SEVERITIES,
            hasHeader ? header.group(4) : null,
            hasTag ? tag.group(1) : null,
            hasTag ? tag.group(2) : null,
            null,
            Map.of(),
            day == null ? rest : text,
            isGood && day != null ? Parse.FULL : Parse.PARTIAL),
        null,
        day,
        hour);
  }

  private static Instant exact(String stamp) {
    if (stamp == null || !EXACT.matcher(stamp).matches()) {
      return null;
    }
    try {
      Instant time = OffsetDateTime.parse(stamp).toInstant();
      return time.isBefore(EARLIEST) || time.isAfter(LATEST) ? null : time;
    } catch (DateTimeException noTime) {
      return null;
    }
  }
}
