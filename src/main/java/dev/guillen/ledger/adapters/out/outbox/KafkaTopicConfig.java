package dev.guillen.ledger.adapters.out.outbox;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Declares the events topic; Spring's KafkaAdmin creates it if it does not exist. */
@Configuration(proxyBeanMethods = false)
class KafkaTopicConfig {

  @Bean
  NewTopic ledgerEventsTopic(OutboxProperties properties) {
    return new NewTopic(properties.topic(), properties.partitions(), properties.replicas());
  }
}
