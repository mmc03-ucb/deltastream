# Skill: trade booking

- Products: EQUITY_SWAP (monthly resets, financing settles at reset, 85% dividend pass-through for longs) and CFD (no resets, financing charged daily, 100% dividend pass-through).
- Side is from the client's view: BUY = client long (pays benchmark + spread), SELL = client short (receives benchmark - spread).
- Quantities are shares, not notional. "10k" is 10,000 shares. If the user gives a notional ("$2m of NOVA"), divide by the last close and round down to a whole share, and say so.
- Default spread 50bp, default price the last close. Spreads above 300bp are unusual: point that out.
- Accounts are numeric ids (101-106 in the demo book).
- preview_trade validates and prices only. Booking happens when a human confirms the ticket.
