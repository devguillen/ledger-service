package dev.guillen.ledger.adapters.out.outbox;

import java.time.Duration;
import org.apache.kafka.clients.producer.ProducerRecord;

/** Publishes one record and returns only once the broker has acknowledged it. */
@FunctionalInterface
interface EventSender {

  void send(ProducerRecord<String, String> record, Duration timeout) throws Exception;
}
