package dev.guillen.ledger.adapters.in.web.dto;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class FreeTextTest {

  /**
   * JSON Schema patterns are searched, not matched, so a client validating against the contract
   * must reach the same verdict as the server (whose Bean Validation matches the whole value).
   */
  @Test
  void thePatternRejectsControlCharactersUnderSearchSemanticsToo() {
    Pattern pattern = Pattern.compile(FreeText.PATTERN);

    assertThat(pattern.matcher("rent \u0000").find()).isFalse();
    assertThat(pattern.matcher("rent").find()).isTrue();
    assertThat(pattern.matcher("").find()).isTrue();
  }
}
