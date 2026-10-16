package dev.guillen.ledger.adapters.out.outbox;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** A setting that would make the relay publish nothing, or spin, is refused at startup. */
class OutboxPropertiesTest {

  private static final Duration S = Duration.ofSeconds(1);

  @Test
  void aBatchSizeBelowOneIsRefused() {
    assertThatThrownBy(() -> new OutboxProperties("t", 6, (short) 1, 0, S, S, S))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("batch-size");
  }

  @Test
  void topicSettingsBelowOneAreRefused() {
    assertThatThrownBy(() -> new OutboxProperties("t", 0, (short) 1, 100, S, S, S))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new OutboxProperties("t", 6, (short) 0, 100, S, S, S))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void durationsThatAreNotPositiveAreRefused() {
    assertThatThrownBy(() -> new OutboxProperties("t", 6, (short) 1, 100, Duration.ZERO, S, S))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new OutboxProperties("t", 6, (short) 1, 100, S, Duration.ZERO, S))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new OutboxProperties("t", 6, (short) 1, 100, S, S, Duration.ZERO))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
