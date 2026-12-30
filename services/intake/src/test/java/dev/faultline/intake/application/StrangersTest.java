package dev.faultline.intake.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class StrangersTest {

  @Test
  void allStrangersTogetherShareOneLimit() {
    Strangers strangers = new Strangers(3);

    assertThat(IntStream.range(0, 3).allMatch(i -> strangers.mayCome())).isTrue();
    assertThat(strangers.mayCome()).isFalse();
  }

  @Test
  void aFloodOfMessagesLeavesRoomForTheQuestionBeforeAnInform() {
    Strangers strangers = new Strangers(3);
    IntStream.range(0, 10).forEach(i -> strangers.mayCome());

    assertThat(IntStream.range(0, 3).allMatch(i -> strangers.mayAsk())).isTrue();
    assertThat(strangers.mayAsk()).isFalse();
  }
}
