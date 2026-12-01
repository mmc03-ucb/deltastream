# Skill: financing breaks

Desk conventions
- Financing accrues daily, ACT/360, on the notional at the current strike (qty x strike). Long pays benchmark + spread; short receives benchmark - spread.
- Swaps settle accrued financing at each monthly reset (RESET_FINANCING) and pro-rata at partial unwinds. CFDs are charged daily and do not appear on reset statements.
- The benchmark is the daily overnight fixing (get_rate_fixes). Weekend accruals carry 3 days on Friday's fixing.

Checks, in order
1. recompute_financing with day_count_basis 360 should reproduce our settled amount. If it does not, stop and report UNKNOWN: our own data is inconsistent.
2. recompute_financing with day_count_basis 365. If it reproduces the counterparty amount (ratio theirs/ours close to 360/365 = 0.9863), the root cause is DAY_COUNT_CONVENTION.
3. Otherwise solve for the spread: recompute at the booked spread + 1bp to get the sensitivity per bp, divide the difference by it, then recompute at the implied spread to confirm. A whole number of bp that reproduces the counterparty amount means FINANCING_SPREAD.
4. If neither fits, compare rate fixings: a single-day difference of roughly notional x (rate difference) x days / 360 suggests a fixing discrepancy (report UNKNOWN with the evidence).
