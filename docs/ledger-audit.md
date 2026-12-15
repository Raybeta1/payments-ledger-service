# Reading the ledger audit report

An administrator can call `GET /api/admin/ledger/verify`. The checks run in
one read-only PostgreSQL snapshot, so concurrent postings cannot move part of
the report to a newer point in time.

| Field | Healthy value |
| --- | --- |
| `totalBalance` | Zero: the system funding accounts offset customer balances. |
| `totalDebits` / `totalCredits` | Equal. These are cumulative posting totals, not current balances. |
| `accountsOutOfBalance` | Zero: each stored balance reconciles to the signed sum of its entries. |
| `unbalancedTransfers` | Zero: each transfer has the exact debit and credit accounts and amount, with no extra entry, and the transfer currency matches both accounts. |
| `consistent` | True only when all the checks above hold. |

Read the numeric fields as exact integers. The aggregate debit and credit
totals can outgrow a signed 64-bit account balance; clients should not round
them through a JavaScript floating-point number.

If the audit flags discrepancies, preserve the data and investigate in a
safe copy before reconciling. Do not edit the postings to make the aggregate
totals match. A clean audit says nothing about settlement lag or pending
Kafka messages; see the [settlement runbook](settlement-troubleshooting.md).
