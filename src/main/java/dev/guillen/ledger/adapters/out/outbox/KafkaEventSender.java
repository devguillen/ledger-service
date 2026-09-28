package dev.guillen.ledger.adapters.out.outbox;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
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
  public void send(ProducerRecord<String, String> record, Duration timeout) throws Exception {
    kafka.send(record).get(timeout.toMillis(), TimeUnit.MILLISECONDS);
  }
}
