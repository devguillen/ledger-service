package dev.guillen.ledger.support;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

/**
 * Base class for tests that run the whole service against real Postgres and Kafka.
 *
 * <p>The database is shared by every test and the ledger tables are append-only, so tests must
 * isolate themselves with fresh accounts and callers instead of cleaning up.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestSecurityConfig.class, TestClockConfig.class})
@ActiveProfiles("test")
public abstract class IntegrationTest {

  @LocalServerPort private int port;

  @Autowired private JsonMapper jsonMapper;

  @DynamicPropertySource
  static void sharedInfrastructure(DynamicPropertyRegistry registry) {
    TestcontainersConfig.register(registry);
  }

  protected Api api() {
    return new Api(port, jsonMapper);
  }
}
