-- Ledger schema. Amounts are bigint minor units; postings are signed (credit +, debit -).

CREATE TABLE accounts (
  id          uuid PRIMARY KEY,
  owner_id    varchar(255) NOT NULL,
  type        varchar(16)  NOT NULL CHECK (type IN ('CUSTOMER', 'SYSTEM')),
  currency    char(3)      NOT NULL,
  balance     bigint       NOT NULL DEFAULT 0,
  held_amount bigint       NOT NULL DEFAULT 0 CHECK (held_amount >= 0),
  created_at  timestamptz  NOT NULL,
  updated_at  timestamptz  NOT NULL,
  CONSTRAINT customer_funds_non_negative
    CHECK (type = 'SYSTEM' OR (balance >= 0 AND balance - held_amount >= 0))
);
CREATE INDEX accounts_owner_idx ON accounts (owner_id, created_at);
CREATE UNIQUE INDEX accounts_one_system_per_currency ON accounts (currency) WHERE type = 'SYSTEM';

CREATE TABLE ledger_transactions (
  id                      uuid PRIMARY KEY,
  type                    varchar(16) NOT NULL
    CHECK (type IN ('DEPOSIT', 'WITHDRAWAL', 'TRANSFER', 'HOLD_CAPTURE', 'REVERSAL')),
  currency                char(3)     NOT NULL,
  description             varchar(500),
  reverses_transaction_id uuid REFERENCES ledger_transactions (id),
  created_at              timestamptz NOT NULL,
  CONSTRAINT only_reversals_reference_a_transaction
    CHECK ((type = 'REVERSAL') = (reverses_transaction_id IS NOT NULL))
);
CREATE UNIQUE INDEX ledger_transactions_reversed_once
  ON ledger_transactions (reverses_transaction_id) WHERE reverses_transaction_id IS NOT NULL;

CREATE TABLE postings (
  seq            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  transaction_id uuid        NOT NULL REFERENCES ledger_transactions (id),
  account_id     uuid        NOT NULL REFERENCES accounts (id),
  amount         bigint      NOT NULL CHECK (amount <> 0),
  balance_after  bigint      NOT NULL,
  created_at     timestamptz NOT NULL,
  CONSTRAINT postings_one_per_account UNIQUE (transaction_id, account_id)
);
CREATE INDEX postings_statement_idx ON postings (account_id, seq DESC);

-- History is immutable: corrections are new (reversal) transactions, never edits.
CREATE FUNCTION forbid_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION '% is append-only', TG_TABLE_NAME USING ERRCODE = 'restrict_violation';
END
$$;

CREATE TRIGGER ledger_transactions_append_only BEFORE UPDATE OR DELETE ON ledger_transactions
  FOR EACH ROW EXECUTE FUNCTION forbid_mutation();
CREATE TRIGGER ledger_transactions_no_truncate BEFORE TRUNCATE ON ledger_transactions
  FOR EACH STATEMENT EXECUTE FUNCTION forbid_mutation();
CREATE TRIGGER postings_append_only BEFORE UPDATE OR DELETE ON postings
  FOR EACH ROW EXECUTE FUNCTION forbid_mutation();
CREATE TRIGGER postings_no_truncate BEFORE TRUNCATE ON postings
  FOR EACH STATEMENT EXECUTE FUNCTION forbid_mutation();

-- Double-entry guard, checked at COMMIT so all legs of a transaction are visible.
CREATE FUNCTION check_transaction_balanced() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  total       bigint;
  legs        int;
  tx_currency char(3);
BEGIN
  SELECT COALESCE(SUM(amount), 0), COUNT(*) INTO total, legs
    FROM postings WHERE transaction_id = NEW.transaction_id;
  IF total <> 0 OR legs < 2 THEN
    RAISE EXCEPTION 'transaction % is unbalanced (sum %, postings %)', NEW.transaction_id, total, legs
      USING ERRCODE = 'check_violation';
  END IF;

  SELECT currency INTO tx_currency FROM ledger_transactions WHERE id = NEW.transaction_id;
  IF EXISTS (SELECT 1 FROM accounts WHERE id = NEW.account_id AND currency <> tx_currency) THEN
    RAISE EXCEPTION 'posting currency mismatch in transaction %', NEW.transaction_id
      USING ERRCODE = 'check_violation';
  END IF;
  RETURN NULL;
END
$$;

CREATE CONSTRAINT TRIGGER postings_balanced AFTER INSERT ON postings
  DEFERRABLE INITIALLY DEFERRED
  FOR EACH ROW EXECUTE FUNCTION check_transaction_balanced();

CREATE TABLE holds (
  id                     uuid PRIMARY KEY,
  account_id             uuid        NOT NULL REFERENCES accounts (id),
  destination_account_id uuid        NOT NULL REFERENCES accounts (id),
  currency               char(3)     NOT NULL,
  amount                 bigint      NOT NULL CHECK (amount > 0),
  status                 varchar(16) NOT NULL CHECK (status IN ('ACTIVE', 'CAPTURED', 'VOIDED', 'EXPIRED')),
  expires_at             timestamptz NOT NULL,
  captured_amount        bigint CHECK (captured_amount > 0 AND captured_amount <= amount),
  capture_transaction_id uuid REFERENCES ledger_transactions (id),
  created_at             timestamptz NOT NULL,
  updated_at             timestamptz NOT NULL,
  CONSTRAINT captured_holds_record_the_capture
    CHECK ((status = 'CAPTURED') = (capture_transaction_id IS NOT NULL AND captured_amount IS NOT NULL))
);
CREATE INDEX holds_active_expiry_idx ON holds (expires_at) WHERE status = 'ACTIVE';
CREATE INDEX holds_active_account_idx ON holds (account_id) WHERE status = 'ACTIVE';

CREATE TABLE idempotency_keys (
  caller_id       varchar(255) NOT NULL,
  idempotency_key varchar(255) NOT NULL,
  fingerprint     char(64)     NOT NULL,
  resource_type   varchar(32),
  resource_id     uuid,
  created_at      timestamptz  NOT NULL,
  PRIMARY KEY (caller_id, idempotency_key)
);
CREATE INDEX idempotency_keys_created_idx ON idempotency_keys (created_at);

CREATE TABLE outbox_events (
  id             uuid PRIMARY KEY,
  aggregate_type varchar(32)  NOT NULL,
  aggregate_id   uuid         NOT NULL,
  event_type     varchar(64)  NOT NULL,
  payload        jsonb        NOT NULL,
  created_at     timestamptz  NOT NULL,
  published_at   timestamptz,
  attempts       int          NOT NULL DEFAULT 0,
  last_error     varchar(1000)
);
CREATE INDEX outbox_unpublished_idx ON outbox_events (created_at, id) WHERE published_at IS NULL;
CREATE INDEX outbox_published_idx ON outbox_events (published_at) WHERE published_at IS NOT NULL;
