-- Migration: V5__add_balance_check_and_idempotency_hash.sql
-- Description: Database-level guard against negative balances, explicit opening balances so every
-- account balance is reconstructible from the ledger, and a request hash for idempotency payload checks.

-- Opening balance = funds an account was created with (external funding, not an internal transfer).
-- Invariant: balance = opening_balance + SUM(CREDIT entries) - SUM(DEBIT entries).
ALTER TABLE accounts ADD COLUMN opening_balance NUMERIC(19, 4) NOT NULL DEFAULT 0.0000;

-- Backfill legacy rows so the invariant holds for accounts created before this migration.
UPDATE accounts a
SET opening_balance = a.balance - COALESCE((
    SELECT SUM(CASE WHEN e.direction = 'CREDIT' THEN e.amount ELSE -e.amount END)
    FROM ledger_entries e
    WHERE e.account_id = a.id
), 0);

ALTER TABLE accounts ADD CONSTRAINT chk_accounts_balance_non_negative CHECK (balance >= 0);
ALTER TABLE accounts ADD CONSTRAINT chk_accounts_opening_balance_non_negative CHECK (opening_balance >= 0);

-- SHA-256 hex of (source, destination, normalized amount, upper-case currency).
-- Nullable only for rows written before V5; every new transfer populates it.
-- Idempotency keys stay globally unique (uq_transfers_idempotency_key); reusing a key with a
-- different payload is rejected with 409 by comparing request_hash.
ALTER TABLE transfers ADD COLUMN request_hash VARCHAR(64);

ALTER TABLE transfers ADD CONSTRAINT chk_transfers_amount_positive CHECK (amount > 0);
