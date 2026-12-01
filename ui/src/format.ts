const usd0 = new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD', maximumFractionDigits: 0 })
const usd2 = new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD', minimumFractionDigits: 2, maximumFractionDigits: 2 })
const int = new Intl.NumberFormat('en-US', { maximumFractionDigits: 0 })

export const fmtUsd = (v: number, cents = false) => (cents ? usd2 : usd0).format(v)
export const fmtInt = (v: number) => int.format(v)

/** Compact magnitude: 1234 -> 1.2K, 6_250_000 -> 6.3M. */
export function fmtCompact(v: number): string {
  const a = Math.abs(v)
  if (a >= 1e9) return (v / 1e9).toFixed(a >= 1e10 ? 0 : 1) + 'B'
  if (a >= 1e6) return (v / 1e6).toFixed(a >= 1e7 ? 0 : 1) + 'M'
  if (a >= 1e3) return (v / 1e3).toFixed(a >= 1e4 ? 0 : 1) + 'K'
  return v.toFixed(0)
}

/** Nanoseconds to a human latency: 542 -> "542 ns", 10_919 -> "10.9 µs", 2_322_431 -> "2.32 ms". */
export function fmtNanos(ns: number): string {
  if (ns < 1_000) return `${Math.round(ns)} ns`
  if (ns < 1_000_000) return `${(ns / 1_000).toFixed(ns < 10_000 ? 2 : 1)} µs`
  if (ns < 1_000_000_000) return `${(ns / 1_000_000).toFixed(ns < 10_000_000 ? 2 : 1)} ms`
  return `${(ns / 1e9).toFixed(2)} s`
}

export const signClass = (v: number) => (v > 0 ? 'pos' : v < 0 ? 'neg' : '')
