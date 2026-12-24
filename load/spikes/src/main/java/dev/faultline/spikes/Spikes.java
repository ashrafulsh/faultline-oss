package dev.faultline.spikes;

import java.time.Duration;

public final class Spikes {

  private Spikes() {}

  public static void main(String[] arguments) throws Exception {
    switch (arguments[0]) {
      case "metric-store" -> MetricStoreSpike.run(seconds(arguments[1]));
      case "trap-receiver" ->
          TrapReceiver.run(
              arguments[1],
              Integer.parseInt(arguments[2]),
              Integer.parseInt(arguments[3]),
              Integer.parseInt(arguments[4]),
              seconds(arguments[5]));
      case "trap-sender" ->
          TrapSender.run(
              arguments[1],
              Integer.parseInt(arguments[2]),
              Integer.parseInt(arguments[3]),
              Integer.parseInt(arguments[4]));
      case "inform-receiver" -> InformSpike.receive(arguments[1], Integer.parseInt(arguments[2]));
      case "inform-device" -> InformSpike.beADeviceThatNeverRestarts(arguments[1]);
      case "replay" -> InformSpike.replay();
      case "topic" -> EventTopic.everything(arguments[1]).forEach(System.out::println);
      case "correlation-graph" -> CorrelationGraphSpike.run();
      case "stream-server" -> LiveStreamSpike.serve();
      case "stream-clients" -> LiveStreamSpike.listen(arguments[1], seconds(arguments[2]));
      default -> throw new IllegalArgumentException("unknown spike: " + arguments[0]);
    }
  }

  private static Duration seconds(String text) {
    return Duration.ofSeconds(Long.parseLong(text));
  }
}
