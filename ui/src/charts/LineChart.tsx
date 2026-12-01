import { useMemo, useRef, useState } from 'react'

export interface Series { name: string; color: string; points: { x: number; y: number }[] }
export interface Marker { x: number; y: number; kind: string; color: string; shape: 'circle' | 'diamond' | 'triangle' | 'square'; label: string }

interface Props {
  series: Series[]
  markers?: Marker[]
  height?: number
  logX?: boolean
  logY?: boolean
  xTicks: { x: number; label: string }[]
  yFormat: (v: number) => string
  xFormat: (v: number) => string
  directLabels?: boolean
  ariaLabel: string
}

const W = 760
const PAD = { l: 64, r: 92, t: 12, b: 28 }

function niceTicks(min: number, max: number, log: boolean): number[] {
  if (log) {
    const out: number[] = []
    for (let e = Math.floor(Math.log10(min)); e <= Math.ceil(Math.log10(max)); e++) out.push(10 ** e)
    return out.filter(v => v >= min / 1.0001 && v <= max * 1.0001)
  }
  const span = max - min || 1
  const step = 10 ** Math.floor(Math.log10(span / 4))
  const m = [1, 2, 5, 10].find(k => span / (step * k) <= 5) ?? 10
  const s = step * m
  const out: number[] = []
  for (let v = Math.ceil(min / s) * s; v <= max + 1e-9; v += s) out.push(v)
  return out
}

/** Thin-line chart with crosshair tooltip, optional event markers and log axes. One y-axis only. */
export function LineChart({ series, markers = [], height = 260, logX, logY, xTicks, yFormat, xFormat, directLabels, ariaLabel }: Props) {
  const [hover, setHover] = useState<number | null>(null)
  const ref = useRef<SVGSVGElement>(null)
  const all = series.flatMap(s => s.points)
  const xs = all.map(p => p.x)
  const ys = all.map(p => p.y).concat(markers.map(m => m.y))
  const tx = (v: number) => (logX ? Math.log10(v) : v)
  const ty = (v: number) => (logY ? Math.log10(Math.max(v, 1e-9)) : v)
  const xMin = Math.min(...xs), xMax = Math.max(...xs)
  let yMin = Math.min(...ys), yMax = Math.max(...ys)
  if (!logY) { const pad = (yMax - yMin) * 0.08 || 1; yMin -= pad; yMax += pad }
  else { yMin = 10 ** Math.floor(Math.log10(yMin)); yMax = 10 ** Math.ceil(Math.log10(yMax)) }
  const sx = (v: number) => PAD.l + ((tx(v) - tx(xMin)) / (tx(xMax) - tx(xMin) || 1)) * (W - PAD.l - PAD.r)
  const sy = (v: number) => height - PAD.b - ((ty(v) - ty(yMin)) / (ty(yMax) - ty(yMin) || 1)) * (height - PAD.t - PAD.b)
  const yTicks = useMemo(() => niceTicks(yMin, yMax, !!logY), [yMin, yMax, logY])
  const xValues = useMemo(() => Array.from(new Set(xs)).sort((a, b) => a - b), [xs.join(',')])

  const onMove = (e: React.MouseEvent) => {
    const r = ref.current!.getBoundingClientRect()
    const px = ((e.clientX - r.left) / r.width) * W
    let best = xValues[0], d = Infinity
    for (const v of xValues) { const dd = Math.abs(sx(v) - px); if (dd < d) { d = dd; best = v } }
    setHover(best)
  }
  const hoverMarkers = hover == null ? [] : markers.filter(m => m.x === hover)

  return (
    <div className="chart">
      <svg ref={ref} viewBox={`0 0 ${W} ${height}`} role="img" aria-label={ariaLabel} onMouseMove={onMove} onMouseLeave={() => setHover(null)}>
        {yTicks.map(t => (
          <g key={t}>
            <line x1={PAD.l} x2={W - PAD.r} y1={sy(t)} y2={sy(t)} className="grid" />
            <text x={PAD.l - 8} y={sy(t)} className="tick" textAnchor="end" dominantBaseline="middle">{yFormat(t)}</text>
          </g>
        ))}
        <line x1={PAD.l} x2={W - PAD.r} y1={height - PAD.b} y2={height - PAD.b} className="axis" />
        {xTicks.map(t => (
          <text key={t.label} x={sx(t.x)} y={height - 8} className="tick" textAnchor="middle">{t.label}</text>
        ))}
        {series.map(s => (
          <polyline key={s.name} fill="none" stroke={s.color} strokeWidth={2} strokeLinejoin="round" strokeLinecap="round"
            points={s.points.map(p => `${sx(p.x)},${sy(p.y)}`).join(' ')} />
        ))}
        {directLabels && spreadLabels(series.flatMap(s => {
          const last = s.points[s.points.length - 1]
          return last ? [{ name: s.name, x: sx(last.x) + 6, y: sy(last.y) }] : []
        })).map(l => <text key={l.name} x={l.x} y={l.y} className="dlabel" dominantBaseline="middle">{l.name}</text>)}
        {markers.map((m, i) => <MarkerShape key={i} m={m} cx={sx(m.x)} cy={sy(m.y)} />)}
        {hover != null && <line x1={sx(hover)} x2={sx(hover)} y1={PAD.t} y2={height - PAD.b} className="crosshair" />}
        {hover != null && series.map(s => {
          const p = s.points.find(q => q.x === hover)
          return p && <circle key={s.name} cx={sx(p.x)} cy={sy(p.y)} r={4} fill={s.color} className="ring" />
        })}
      </svg>
      {hover != null && (
        <div className="tooltip" style={{ left: `${(sx(hover) / W) * 100}%` }}>
          <div className="tt-title">{xFormat(hover)}</div>
          {series.map(s => {
            const p = s.points.find(q => q.x === hover)
            return p && <div key={s.name} className="tt-row"><span className="swatch" style={{ background: s.color }} />{s.name}<b>{yFormat(p.y)}</b></div>
          })}
          {hoverMarkers.map((m, i) => <div key={i} className="tt-row"><span className="swatch" style={{ background: m.color }} />{m.label}</div>)}
        </div>
      )}
    </div>
  )
}

/** Nudges end-of-line labels apart vertically so they never overlap (min 13px between baselines). */
export function spreadLabels<T extends { y: number }>(labels: T[], gap = 13): T[] {
  const sorted = [...labels].sort((a, b) => a.y - b.y).map(l => ({ ...l }))
  for (let i = 1; i < sorted.length; i++) {
    if (sorted[i].y - sorted[i - 1].y < gap) sorted[i].y = sorted[i - 1].y + gap
  }
  return sorted
}

function MarkerShape({ m, cx, cy }: { m: Marker; cx: number; cy: number }) {
  const r = 5
  const common = { fill: m.color, className: 'ring' }
  switch (m.shape) {
    case 'diamond': return <polygon points={`${cx},${cy - r - 1} ${cx + r + 1},${cy} ${cx},${cy + r + 1} ${cx - r - 1},${cy}`} {...common} />
    case 'triangle': return <polygon points={`${cx},${cy - r - 1} ${cx + r + 1},${cy + r} ${cx - r - 1},${cy + r}`} {...common} />
    case 'square': return <rect x={cx - r} y={cy - r} width={2 * r} height={2 * r} rx={1.5} {...common} />
    default: return <circle cx={cx} cy={cy} r={r} {...common} />
  }
}
