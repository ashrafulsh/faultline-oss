package dev.faultline.intake.application;

public interface SpoolGauge {

  record Use(long bytes, long mostBytes, int lanes) {}

  Use use();
}
