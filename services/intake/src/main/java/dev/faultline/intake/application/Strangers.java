package dev.faultline.intake.application;

import dev.faultline.intake.domain.TokenBucket;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class Strangers {

  private final TokenBucket bucket;

  Strangers(@Value("${faultline.fair-share.unregistered-per-second}") int perSecond) {
    bucket = new TokenBucket(perSecond, perSecond, System::nanoTime);
  }

  boolean mayCome() {
    return bucket.take();
  }
}
