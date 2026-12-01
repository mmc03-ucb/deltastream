# Skill: dividend breaks

Desk conventions
- On the ex-date, a long swap holder receives 85% of the gross dividend (15% withholding pass-through). A long CFD holder receives 100%. A short (swap or CFD) pays 100% of the gross (manufactured dividend).
- Gross = |open quantity on ex-date| x gross dividend per share. get_cashflows(DIVIDEND) rows carry qty and the per-share amount in `price`.

Checks, in order
1. Counterparty amount is 0 (or our amount is 0): a cash flow exists on one side only. Root cause MISSING_CASHFLOW. Confirm the dividend event in get_lifecycle_events and give its journal seq.
2. Counterparty amount equals the gross while ours is 85% of gross on a long swap: DIVIDEND_PASS_THROUGH.
3. Amounts differ by exactly qty x (difference in per-share amount): the two sides used different dividend amounts (a corporate-action data issue). Report UNKNOWN unless one of the categories fits, and say so.
4. Amounts differ by per-share x (difference in quantity): a position difference on the ex-date; check unwinds around the ex-date.
