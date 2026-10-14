package dev.guillen.ledger.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.support.IntegrationTest;
import org.apache.catalina.connector.Connector;
import org.apache.coyote.http11.AbstractHttp11Protocol;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ApplicationContext;
import org.springframework.web.filter.FormContentFilter;
import org.springframework.web.multipart.MultipartResolver;

/**
 * The body limit counts what the application reads through the request. Multipart and form parsing
 * read the body inside the servlet container instead, so they are switched off (the API accepts
 * JSON only), and the container's own limits match the body limit.
 */
class BodyParsingConfigIT extends IntegrationTest {

  private static final int LIMIT = 64 * 1024;

  @Autowired ApplicationContext context;

  @Test
  void neitherMultipartNorFormBodiesAreParsed() {
    assertThat(context.getBeanNamesForType(MultipartResolver.class)).isEmpty();
    assertThat(context.getBeanNamesForType(FormContentFilter.class)).isEmpty();
  }

  @Test
  void theContainerReadsAndDrainsNoMoreThanTheBodyLimit() {
    Connector connector =
        ((TomcatWebServer) ((WebServerApplicationContext) context).getWebServer())
            .getTomcat()
            .getConnector();

    assertThat(connector.getMaxPostSize()).isEqualTo(LIMIT);
    assertThat(((AbstractHttp11Protocol<?>) connector.getProtocolHandler()).getMaxSwallowSize())
        .isEqualTo(LIMIT);
  }
}
