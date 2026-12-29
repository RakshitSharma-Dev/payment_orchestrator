-- Should return zero rows. Any row is a payment whose debits and credits do not balance.
SELECT payment_id,
       sum(CASE WHEN direction = 'DEBIT' THEN amount_minor ELSE -amount_minor END) AS net_minor
FROM ledger_entries
GROUP BY payment_id
HAVING sum(CASE WHEN direction = 'DEBIT' THEN amount_minor ELSE -amount_minor END) <> 0;

-- Useful sanity check: one CAPTURE pair per captured payment.
SELECT p.status,
       count(DISTINCT p.id)                     AS payments,
       count(l.id)                              AS ledger_lines,
       count(l.id) FILTER (WHERE l.entry_kind = 'CAPTURE') AS capture_lines,
       count(l.id) FILTER (WHERE l.entry_kind = 'REFUND')  AS refund_lines
FROM payments p
LEFT JOIN ledger_entries l ON l.payment_id = p.id
GROUP BY p.status
ORDER BY p.status;
