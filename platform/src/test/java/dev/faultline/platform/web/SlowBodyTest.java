package dev.faultline.platform.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;

class SlowBodyTest {

  private final AtomicLong seconds = new AtomicLong();
  private final Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);

  private Clock moving() {
    return new Clock() {
      @Override
      public ZoneOffset getZone() {
        return ZoneOffset.UTC;
      }

      @Override
      public Clock withZone(ZoneId zone) {
        return this;
      }

      @Override
      public Instant instant() {
        return Instant.ofEpochSecond(seconds.get());
      }
    };
  }

  private InputStream oneByteEachSecond(int bytes) {
    return new InputStream() {
      private int left = bytes;

      @Override
      public int read() {
        throw new UnsupportedOperationException();
      }

      @Override
      public int read(byte[] target, int from, int most) {
        if (left == 0) {
          return -1;
        }
        left--;
        seconds.incrementAndGet();
        target[from] = 'x';
        return 1;
      }
    };
  }

  @Test
  void bodyHasAMinuteToArrive() throws IOException {
    assertThat(IdempotentCalls.read(oneByteEachSecond(60), 1000, moving())).hasSize(60);

    assertThatThrownBy(() -> IdempotentCalls.read(oneByteEachSecond(61), 1000, moving()))
        .isInstanceOfSatisfying(
            ErrorResponseException.class,
            late -> assertThat(late.getStatusCode()).isEqualTo(HttpStatus.REQUEST_TIMEOUT));
  }

  @Test
  void neverMoreIsKeptThanWanted() throws IOException {
    byte[] content = new byte[200_000];

    assertThat(IdempotentCalls.read(new ByteArrayInputStream(content), 150_001, clock))
        .hasSize(150_001);
    assertThat(IdempotentCalls.read(new ByteArrayInputStream(content), 200_001, clock))
        .isEqualTo(content);
  }
}
