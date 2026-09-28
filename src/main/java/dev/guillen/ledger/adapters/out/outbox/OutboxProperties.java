package dev.guillen.ledger.adapters.out.outbox;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param topic Kafka topic for ledger events
 * @param partitions partitions when the topic is created by the service
 * @param replicas replication factor when the topic is created by the service
 * @param batchSize maximum events claimed per relay run
 * @param sendTimeout how long to wait for the broker to acknowledge one event
 * @param retention how long published events are kept before housekeeping purges them
 * @param pollInterval pause between relay runs when the outbox is drained
 */
@ConfigurationProperties("ledger.outbox")
public record OutboxProperties(
    @DefaultValue("ledger.events.v1") String topic,
    @DefaultValue("6") int partitions,
    @DefaultValue("1") short replicas,
    @DefaultValue("100") int batchSize,
    @DefaultValue("5s") Duration sendTimeout,
    @DefaultValue("7d") Duration retention,
    @DefaultValue("500ms") Duration pollInterval) {}
