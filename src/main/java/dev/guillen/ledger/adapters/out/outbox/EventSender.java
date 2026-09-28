package dev.guillen.ledger.adapters.out.outbox;

import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.producer.ProducerRecord;

/** Hands one record to the broker; the future completes when the broker has acknowledged it. */
@FunctionalInterface
interface EventSender {

  CompletableFuture<?> send(ProducerRecord<String, String> record);
}
