# Reading account statements

`GET /api/accounts/{accountId}/entries?limit=50` returns the newest entries
first by entry ID. Each entry belongs to that account, and `amount` is
expressed in its currency's minor units. Debit and credit are separate
directions, not signs on the amount.

To continue, pass the last returned entry ID as `beforeId` on the same
account, for example `?limit=50&beforeId=812`. The boundary is exclusive;
there is no need to subtract one. A page with no entries ends the scan.
The limit defaults to 50 and is clamped to 1–500. An explicit cursor must
be a positive integer. Keep ID values exact when passing them back.

Newer entries do not shift an older page as they would with offsets.
Separate requests are not one transaction or a historical snapshot. For
an exact point-in-time reconciliation, use a database snapshot rather
than a live multi-request export.
