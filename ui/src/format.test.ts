import { describe, expect, it } from 'vitest'
import { fmtCompact, fmtNanos, fmtUsd } from './format'

describe('format', () => {
  it('formats latencies across units', () => {
    expect(fmtNanos(542)).toBe('542 ns')
    expect(fmtNanos(10_919)).toBe('10.9 µs')
    expect(fmtNanos(2_322_431)).toBe('2.32 ms')
  })
  it('formats compact magnitudes', () => {
    expect(fmtCompact(6_254_400)).toBe('6.3M')
    expect(fmtCompact(206_160_328)).toBe('206M')
    expect(fmtCompact(950)).toBe('950')
  })
  it('formats money', () => {
    expect(fmtUsd(-458.3333, true)).toBe('-$458.33')
  })
})

import { spreadLabels } from './charts/LineChart'

describe('spreadLabels', () => {
  it('keeps labels at least the gap apart', () => {
    const out = spreadLabels([{ y: 100 }, { y: 104 }, { y: 50 }, { y: 101 }])
    const ys = out.map(l => l.y)
    expect(ys).toEqual([50, 100, 113, 126])
  })
})
