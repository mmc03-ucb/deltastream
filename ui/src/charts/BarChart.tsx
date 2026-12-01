import { useState } from 'react'

interface Bar { label: string; value: number; note?: string }

/** Horizontal bars for one measure: one hue, value labels at the bar ends, per-bar hover tooltip. */
export function BarChart({ bars, format, color = 'var(--series-1)', ariaLabel }: { bars: Bar[]; format: (v: number) => string; color?: string; ariaLabel: string }) {
  const [hover, setHover] = useState<number | null>(null)
  const W = 760, rowH = 30, gap = 2, labelW = 230, valueW = 90
  const H = bars.length * (rowH + gap)
  const max = Math.max(...bars.map(b => b.value)) || 1
  const sx = (v: number) => (v / max) * (W - labelW - valueW)
  return (
    <div className="chart">
      <svg viewBox={`0 0 ${W} ${H}`} role="img" aria-label={ariaLabel} onMouseLeave={() => setHover(null)}>
        {bars.map((b, i) => {
          const y = i * (rowH + gap)
          const w = Math.max(2, sx(b.value))
          return (
            <g key={b.label} onMouseEnter={() => setHover(i)}>
              <rect x={0} y={y} width={W} height={rowH} fill="transparent" />
              <text x={labelW - 10} y={y + rowH / 2} className="tick strong" textAnchor="end" dominantBaseline="middle">{b.label}</text>
              {/* 4px rounded data end, square at the baseline */}
              <path d={`M${labelW},${y + 6} h${w - 4} a4,4 0 0 1 4,4 v${rowH - 20} a4,4 0 0 1 -4,4 h${-(w - 4)} z`} fill={color} opacity={hover == null || hover === i ? 1 : 0.55} />
              <text x={labelW + w + 8} y={y + rowH / 2} className="tick strong" dominantBaseline="middle">{format(b.value)}</text>
            </g>
          )
        })}
      </svg>
      {hover != null && bars[hover].note && (
        <div className="tooltip" style={{ left: '60%', top: hover * 32 }}>
          <div className="tt-title">{bars[hover].label}</div>
          <div className="tt-row">{bars[hover].note}</div>
        </div>
      )}
    </div>
  )
}
