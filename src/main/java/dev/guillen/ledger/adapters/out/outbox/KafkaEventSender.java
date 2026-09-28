package dev.guillen.ledger.adapters.out.outbox;

import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

@Component
class KafkaEventSender implements EventSender {

  private final KafkaTemplate<String, String> kafka;

  KafkaEventSender(KafkaTemplate<String, String> kafka) {
    this.kafka = kafka;
  }

  @Override
  public CompletableFuture<?> send(ProducerRecord<String, String> record) {
    return kafka.send(record);
  }
}
