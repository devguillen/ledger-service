package dev.guillen.ledger.support;

import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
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

  // The broker has been seen to exit while starting on a CI runner. Shared by the whole JVM, one
  // failed start takes every integration test down with it, so it gets a few attempts.
  static final KafkaContainer KAFKA =
      new KafkaContainer("apache/kafka-native:4.3.1").withStartupAttempts(3);

  static {
    POSTGRES.start();
    KAFKA.start();
  }

  private TestcontainersConfig() {}

  public static String kafkaBootstrapServers() {
    return KAFKA.getBootstrapServers();
  }

  /** A database of its own in the shared container, for tests that run the migrations. */
  public record ScratchDatabase(String name, DataSource dataSource) {

    public void drop() {
      JdbcClient.create(TestcontainersConfig.dataSource(POSTGRES.getDatabaseName()))
          .sql("DROP DATABASE IF EXISTS " + name + " WITH (FORCE)")
          .update();
    }
  }

  public static ScratchDatabase freshDatabase() {
    String name = "scratch_" + UUID.randomUUID().toString().replace("-", "");
    JdbcClient.create(dataSource(POSTGRES.getDatabaseName()))
        .sql("CREATE DATABASE " + name)
        .update();
    return new ScratchDatabase(name, dataSource(name));
  }

  private static DataSource dataSource(String database) {
    String url =
        "jdbc:postgresql://%s:%d/%s"
            .formatted(
                POSTGRES.getHost(),
                POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT),
                database);
    return new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword());
  }

  static void register(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
    registry.add("spring.datasource.username", POSTGRES::getUsername);
    registry.add("spring.datasource.password", POSTGRES::getPassword);
    registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
  }
}
