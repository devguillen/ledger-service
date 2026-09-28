-- One settlement account per supported currency. It represents money held outside the platform
-- (bank, payment rails) and normally carries a negative balance. Ids match CurrencyCode.
INSERT INTO accounts (id, owner_id, type, currency, balance, held_amount, created_at, updated_at) VALUES
  ('00000000-0000-7000-8000-000000000986', 'system', 'SYSTEM', 'BRL', 0, 0, now(), now()),
  ('00000000-0000-7000-8000-000000000840', 'system', 'SYSTEM', 'USD', 0, 0, now(), now()),
  ('00000000-0000-7000-8000-000000000978', 'system', 'SYSTEM', 'EUR', 0, 0, now(), now());
