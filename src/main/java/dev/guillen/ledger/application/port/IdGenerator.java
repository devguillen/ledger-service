package dev.guillen.ledger.application.port;

import java.util.UUID;

public interface IdGenerator {

  UUID next();
}
