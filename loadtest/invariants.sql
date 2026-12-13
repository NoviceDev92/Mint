\echo '--- Row counts'
SELECT (SELECT COUNT(*) FROM accounts) AS accounts,
       (SELECT COUNT(*) FROM transfers) AS transfers,
       (SELECT COUNT(*) FROM transfers WHERE status = 'COMPLETED') AS completed_transfers,
       (SELECT COUNT(*) FROM ledger_entries) AS ledger_entries;

\echo '--- Money conservation: total balance vs total opening balance'
SELECT SUM(balance) AS total_balance,
       SUM(opening_balance) AS total_opening_balance,
       SUM(balance) - SUM(opening_balance) AS difference
FROM accounts;

\echo '--- Ledger net: SUM(credits) - SUM(debits) (must be 0)'
SELECT COALESCE(SUM(CASE WHEN direction = 'CREDIT' THEN amount ELSE -amount END), 0) AS ledger_net
FROM ledger_entries;

\echo '--- Accounts where balance <> opening_balance + credits - debits (must be 0)'
SELECT COUNT(*) AS drifted_accounts
FROM (
    SELECT a.id
    FROM accounts a
    LEFT JOIN ledger_entries e ON e.account_id = a.id
    GROUP BY a.id, a.balance, a.opening_balance
    HAVING a.balance <> a.opening_balance
        + COALESCE(SUM(CASE WHEN e.direction = 'CREDIT' THEN e.amount END), 0)
        - COALESCE(SUM(CASE WHEN e.direction = 'DEBIT' THEN e.amount END), 0)
) drifted;

\echo '--- Completed transfers without exactly 2 ledger entries (must be 0)'
SELECT COUNT(*) AS malformed_transfers
FROM transfers t
WHERE t.status = 'COMPLETED'
  AND (SELECT COUNT(*) FROM ledger_entries e WHERE e.transfer_id = t.id) <> 2;

\echo '--- Duplicate idempotency keys (must be 0) and negative balances (must be 0)'
SELECT (SELECT COUNT(*) FROM (SELECT idempotency_key FROM transfers GROUP BY idempotency_key HAVING COUNT(*) > 1) d) AS duplicate_keys,
       (SELECT COUNT(*) FROM accounts WHERE balance < 0) AS negative_balances;
