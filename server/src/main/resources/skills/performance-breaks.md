# Skill: performance breaks (resets and unwinds)

Desk conventions
- At a swap reset, performance = qty x (reset price - strike before the reset); the strike then moves to the reset price. The reset price is the underlying's close on the reset date.
- At an unwind, performance = closed qty x (unwind price - strike) x side sign (+1 long, -1 short). The strike does not change.
- get_cashflows rows give qty, price (reset or unwind price) and strike_before for each settlement.

Checks
- Reset: implied counterparty price = strike_before + theirs / qty. Look it up in get_market_data for the days before the reset date. If it equals another day's close, the counterparty used a stale fixing: RESET_PRICE.
- Unwind: implied counterparty quantity = theirs / (side sign x (price - strike_before)). If it is a whole number different from our closed quantity, the root cause is UNWIND_QUANTITY. Confirm our quantity against the UNWIND event in get_lifecycle_events.
- If the implied price is not any close and the implied quantity is not whole, report UNKNOWN with both figures.
