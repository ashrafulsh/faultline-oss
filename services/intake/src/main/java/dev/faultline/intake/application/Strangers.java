package dev.faultline.intake.application;

import dev.faultline.intake.domain.TokenBucket;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class Strangers {

  private final TokenBucket messages;
  private final TokenBucket questions;

  Strangers(@Value("${faultline.fair-share.unregistered-per-second}") int perSecond) {
    messages = new TokenBucket(perSecond, perSecond, System::nanoTime);
    questions = new TokenBucket(perSecond, perSecond, System::nanoTime);
  }

  boolean mayCome() {
    return messages.take();
  }

  boolean mayAsk() {
    return questions.take();
  }
}
