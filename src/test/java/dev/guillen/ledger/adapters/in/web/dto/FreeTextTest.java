package dev.guillen.ledger.adapters.in.web.dto;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class FreeTextTest {

  private static final List<String> SAMPLES =
      List.of("rent", "", "rent \u0000", "rent\n", "\nrent", "a\u0007b", "rent\ud800");

  /**
   * JSON Schema patterns are ECMA-262 regular expressions, searched rather than matched, so a
   * client validating against the contract must reach the server's verdict (Bean Validation matches
   * the whole value). In ECMA-262, {@code $} matches only at the end of the input; java.util.regex
   * (like Python's re) also matches before a final line terminator, so the search below uses {@code
   * \z}, which is what ECMA-262's {@code $} means.
   */
  @Test
  void aClientSearchingWithTheContractPatternReachesTheServersVerdict() {
    Pattern client = Pattern.compile(FreeText.PATTERN.replaceFirst("\\$$", "\\\\z"));
    Pattern server = Pattern.compile(FreeText.PATTERN);

    for (String sample : SAMPLES) {
      assertThat(client.matcher(sample).find())
          .as("%s", sample.codePoints().boxed().toList())
          .isEqualTo(server.matcher(sample).matches());
    }
  }

  @Test
  void onlyTextWithoutControlCharactersOrUnpairedSurrogatesIsAccepted() {
    Pattern server = Pattern.compile(FreeText.PATTERN);

    assertThat(SAMPLES.stream().filter(sample -> server.matcher(sample).matches()))
        .containsExactly("rent", "");
  }
}
