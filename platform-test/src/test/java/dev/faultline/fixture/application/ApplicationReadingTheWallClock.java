package dev.faultline.fixture.application;

import java.time.LocalDate;
import java.time.ZoneOffset;

public final class ApplicationReadingTheWallClock {

  public LocalDate today() {
    return LocalDate.now(ZoneOffset.UTC);
  }
}
