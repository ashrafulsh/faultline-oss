package dev.faultline.intake.domain;

import java.time.ZoneId;

public record SyslogSource(Sender sender, ZoneId zone) {}
