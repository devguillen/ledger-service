package dev.guillen.ledger.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Real infrastructure for integration tests. Containers are JVM-wide singletons so every cached
 * Spring context shares one Postgres and one Kafka.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfig {

  static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer("postgres:17-alpine")
          .withDatabaseName("ledger")
          .withCommand("postgres", "-c", "max_connections=300");

  static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka-native:4.3.1");

  static {
    POSTGRES.start();
    KAFKA.start();
  }

  public static String kafkaBootstrapServers() {
    return KAFKA.getBootstrapServers();
  }

  // destroyMethod = "": the containers outlive any single context (a @DirtiesContext test must not
  // stop them for everyone else); Testcontainers' Ryuk removes them when the JVM exits.
  @Bean(destroyMethod = "")
  @ServiceConnection
  PostgreSQLContainer postgres() {
    return POSTGRES;
  }

  @Bean(destroyMethod = "")
  @ServiceConnection
  KafkaContainer kafka() {
    return KAFKA;
  }
}
