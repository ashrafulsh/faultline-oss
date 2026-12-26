package dev.faultline.simnet;

import dev.faultline.simnet.Plan.Event;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import tools.jackson.databind.json.JsonMapper;

final class Messages {

  record File(String name, String content) {}

  static final Duration PERIOD = Duration.ofMinutes(15);

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final DateTimeFormatter BEGIN = format("yyyyMMdd.HHmmxx");
  private static final DateTimeFormatter END = format("HHmmxx");
  private static final Map<String, Integer> SYSLOG_SEVERITY =
      Map.of("critical", 2, "major", 3, "minor", 4, "warning", 4, "cleared", 5);
  private static final String[] COUNTERS = {
    "RRC.ConnEstabAtt.Sum", "RRC.ConnEstabSucc.Sum", "DRB.UEThpDl", "RRU.PrbTotDl"
  };
  private static final int[] LARGEST = {4_000, 3_900, 90_000, 100};
  private static final int CELLS = 3;
  private static final int LOCAL_7 = 23;

  private Messages() {}

  static String syslog(Event event, Instant time) {
    return "<%d>1 %s %s simnet - %s - %s"
        .formatted(
            LOCAL_7 * 8 + SYSLOG_SEVERITY.getOrDefault(event.severity(), 5),
            time,
            event.element(),
            event.code().isEmpty() ? "-" : event.code(),
            event.text());
  }

  static String ves(Event event, Instant raised, Instant time) {
    String id = event.element() + "-" + raised.toEpochMilli() + "-" + event.instance();
    boolean isCleared = event.severity().equals("cleared");
    Map<String, Object> header =
        Map.ofEntries(
            Map.entry("version", "4.1"),
            Map.entry("vesEventListenerVersion", "7.2.1"),
            Map.entry("domain", "fault"),
            Map.entry("eventName", "Fault_Simnet_" + event.code()),
            Map.entry("eventId", id),
            Map.entry("sequence", isCleared ? 1 : 0),
            Map.entry("priority", "Normal"),
            Map.entry("reportingEntityName", event.element()),
            Map.entry("sourceName", event.element()),
            Map.entry("startEpochMicrosec", raised.toEpochMilli() * 1_000),
            Map.entry("lastEpochMicrosec", time.toEpochMilli() * 1_000));
    Map<String, Object> fault =
        Map.of(
            "faultFieldsVersion",
            "4.0",
            "alarmCondition",
            event.code(),
            "alarmInterfaceA",
            event.resource(),
            "eventSeverity",
            isCleared ? "NORMAL" : event.severity().toUpperCase(Locale.ROOT),
            "eventSourceType",
            "other",
            "specificProblem",
            event.text().isEmpty() ? event.code() : event.text(),
            "vfStatus",
            "Active");
    return JSON.writeValueAsString(
        Map.of("event", Map.of("commonEventHeader", header, "faultFields", fault)));
  }

  static File performance(Event event, Instant end) {
    Instant begin = end.minus(PERIOD);
    boolean isCorrected = event.code().equals("corrected");
    String types =
        IntStream.range(0, COUNTERS.length)
            .mapToObj(
                place ->
                    "        <measType p=\"%d\">%s</measType>\n"
                        .formatted(place + 1, COUNTERS[place]))
            .collect(Collectors.joining());
    String cells =
        IntStream.rangeClosed(1, CELLS)
            .mapToObj(cell -> cell(event, cell, begin, isCorrected))
            .collect(Collectors.joining());
    String content =
        """
        <?xml version="1.0" encoding="UTF-8"?>
        <measDataFile xmlns="http://www.3gpp.org/ftp/specs/archive/28_series/28.532#measData">
          <fileHeader fileFormatVersion="28.532 V16.0.0" vendorName="Faultline simulator">
            <measData beginTime="%s"/>
          </fileHeader>
          <measData>
            <measEntity localDn="ManagedElement=%s"/>
            <measInfo measInfoId="cell">
              <granPeriod duration="PT%dS" endTime="%s"/>
        %s%s    </measInfo>
          </measData>
          <fileFooter>
            <measData endTime="%s"/>
          </fileFooter>
        </measDataFile>
        """
            .formatted(begin, event.element(), PERIOD.toSeconds(), end, types, cells, end);
    String name = "A" + BEGIN.format(begin) + "-" + END.format(end) + "_" + event.element();
    return new File(name + (isCorrected ? "_-_2" : "") + ".xml", content);
  }

  private static String cell(Event event, int number, Instant begin, boolean isCorrected) {
    String name = event.element() + "-" + number;
    Lot lot = new Lot(name + " " + begin);
    String results =
        IntStream.range(0, COUNTERS.length)
            .mapToObj(
                place -> {
                  long value = LARGEST[place] / 2 + lot.below(COUNTERS[place], LARGEST[place] / 2);
                  return "          <r p=\"%d\">%d</r>\n"
                      .formatted(place + 1, isCorrected ? value * 9 / 10 : value);
                })
            .collect(Collectors.joining());
    boolean isSuspect = event.code().equals("suspect");
    return """
              <measValue measObjLdn="ManagedElement=%s/Cell=%s">
        %s%s      </measValue>
        """
        .formatted(
            event.element(), name, results, isSuspect ? "          <suspect>true</suspect>\n" : "");
  }

  private static DateTimeFormatter format(String pattern) {
    return DateTimeFormatter.ofPattern(pattern, Locale.ROOT).withZone(ZoneOffset.UTC);
  }
}
