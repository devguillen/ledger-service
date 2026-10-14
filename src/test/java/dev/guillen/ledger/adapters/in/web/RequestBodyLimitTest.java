package dev.guillen.ledger.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.tracing.Tracer;
import jakarta.servlet.FilterChain;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.util.unit.DataSize;
import tools.jackson.databind.json.JsonMapper;

/** The limit holds whoever reads the body: Spring MVC, or a filter further down the chain. */
class RequestBodyLimitTest {

  private final RequestBodyLimit filter =
      new RequestBodyLimit(
          DataSize.ofKilobytes(64),
          new ProblemResponseWriter(
              JsonMapper.builder().build(),
              new TraceIds(new StaticListableBeanFactory().getBeanProvider(Tracer.class))));

  @Test
  void aFilterThatReadsPastTheLimitGetsA413Problem() throws Exception {
    MockHttpServletRequest request = chunkedRequest(64 * 1024 + 1);
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain readsEverything = (req, res) -> req.getInputStream().readAllBytes();

    filter.doFilter(request, response, readsEverything);

    assertThat(response.getStatus()).isEqualTo(413);
    assertThat(response.getContentType()).isEqualTo("application/problem+json");
    assertThat(response.getContentAsString()).contains("\"code\":\"CONTENT_TOO_LARGE\"");
  }

  @Test
  void otherFailuresAreNotTurnedInto413() {
    MockHttpServletRequest request = chunkedRequest(10);
    FilterChain fails =
        (req, res) -> {
          throw new IOException("broken pipe");
        };

    assertThatThrownBy(() -> filter.doFilter(request, new MockHttpServletResponse(), fails))
        .hasMessage("broken pipe");
  }

  /** A request whose body arrives chunked: no Content-Length. */
  private static MockHttpServletRequest chunkedRequest(int bytes) {
    MockHttpServletRequest request =
        new MockHttpServletRequest("PUT", "/v1/transfers") {
          @Override
          public long getContentLengthLong() {
            return -1;
          }
        };
    request.setContent(new byte[bytes]);
    return request;
  }
}
