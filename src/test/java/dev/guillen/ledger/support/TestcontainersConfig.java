package dev.guillen.ledger.support;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Real infrastructure for integration tests: one Postgres and one Kafka per JVM, shared by every
 * Spring context.
 *
 * <p>They are deliberately not Spring beans. Spring Boot stops container beans when their context
 * closes, so a {@code @DirtiesContext} test would pull the database out from under every other
 * cached context. Contexts only receive connection properties; Testcontainers' Ryuk removes the
 * containers when the JVM exits.
 */
public final class TestcontainersConfig {

  static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer("postgres:17-alpine")
          .withDatabaseName("ledger")
          .withCommand("postgres", "-c", "max_connections=300");

  static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka-native:4.3.1");

  static {
    POSTGRES.start();
    KAFKA.start();
  }

  private TestcontainersConfig() {}

  public static String kafkaBootstrapServers() {
    return KAFKA.getBootstrapServers();
  }

  static void register(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
    registry.add("spring.datasource.username", POSTGRES::getUsername);
    registry.add("spring.datasource.password", POSTGRES::getPassword);
    registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
  }
}
