import { useEffect, useMemo, useState } from 'react'
import { api, type ContractDetail, type Position } from '../api'
import { LineChart, type Marker } from '../charts/LineChart'
import { fmtInt, fmtUsd, signClass } from '../format'

const MARKERS: Record<string, { color: string; shape: Marker['shape']; label: string }> = {
  BOOK_TRADE: { color: 'var(--series-3)', shape: 'square', label: 'Booked' },
  RESET: { color: 'var(--series-2)', shape: 'circle', label: 'Reset' },
  DIVIDEND: { color: 'var(--series-4)', shape: 'diamond', label: 'Dividend ex-date' },
  UNWIND: { color: 'var(--critical)', shape: 'triangle', label: 'Unwind' },
}

const day = (iso: string) => Math.round(Date.parse(iso + 'T00:00:00Z') / 86_400_000)
const isoOf = (d: number) => new Date(d * 86_400_000).toISOString().slice(0, 10)

export function ContractView({ id, version, onPick }: { id: number | null; version: number; onPick: (id: number) => void }) {
  const [positions, setPositions] = useState<Position[]>([])
  const [detail, setDetail] = useState<ContractDetail | null>(null)
  const [showAccruals, setShowAccruals] = useState(false)
  useEffect(() => { api.positions().then(p => { setPositions(p); if (id == null && p.length) onPick(p[0].contractId) }) }, [version])
  useEffect(() => { if (id != null) api.contract(id).then(setDetail) }, [id, version])

  const chart = useMemo(() => {
    if (!detail) return null
    const pts = detail.prices.map(p => ({ x: day(p.date), y: p.close }))
    const priceAt = new Map(pts.map(p => [p.x, p.y]))
    const markers: Marker[] = detail.events.flatMap(e => {
      const m = MARKERS[e.type]
      const x = day(e.date)
      const y = e.type === 'DIVIDEND' ? priceAt.get(x) : e.price
      if (!m || y == null) return []
      const what = e.type === 'DIVIDEND' ? `${m.label} $${e.value.toFixed(2)}/sh` : e.type === 'UNWIND' ? `${m.label} ${fmtInt(e.qty)} @ ${e.price.toFixed(2)}` : `${m.label} @ ${e.price.toFixed(2)}`
      return [{ x, y, kind: e.type, color: m.color, shape: m.shape, label: `#${e.seq} ${what}` }]
    })
    const step = Math.max(1, Math.floor(pts.length / 6))
    const xTicks = pts.filter((_, i) => i % step === 0).map(p => ({ x: p.x, label: isoOf(p.x).slice(5) }))
    return { pts, markers, xTicks }
  }, [detail])

  if (!detail || !chart) return <div className="card muted">Loading…</div>
  const p = detail.position
  const flows = detail.cashflows.filter(f => showAccruals || !f.type.startsWith('FINANCING_'))
  const kinds = Array.from(new Set(detail.events.map(e => e.type))).filter(k => MARKERS[k])

  return (
    <>
      <div className="card">
        <div className="row" style={{ justifyContent: 'space-between' }}>
          <div>
            <h2>Contract {p.contractId} · {p.ticker} {p.product === 'CFD' ? 'CFD' : 'equity swap'} · {p.side} · account {p.accountId}</h2>
            <p className="desc">Price path of the underlying with every lifecycle event from the journal (sequence numbers in the tooltip). Strike {p.strike.toFixed(2)}, spread {p.spreadBps.toFixed(0)}bp, {p.resets} resets, status {p.status}.</p>
          </div>
          <select value={p.contractId} onChange={e => onPick(Number(e.target.value))} style={{ background: 'var(--surface-2)', color: 'var(--text-primary)', border: '1px solid var(--border)', borderRadius: 8, padding: '6px 8px' }}>
            {positions.map(q => <option key={q.contractId} value={q.contractId}>#{q.contractId} {q.ticker} {q.product === 'CFD' ? 'CFD' : 'swap'} {q.side}</option>)}
          </select>
        </div>
        <div className="legend">
          <span><span className="swatch" style={{ background: 'var(--series-1)', height: 2, width: 14 }} />{p.ticker} close</span>
          {kinds.map(k => <span key={k}><span className="swatch" style={{ background: MARKERS[k].color }} />{MARKERS[k].label}</span>)}
        </div>
        <LineChart ariaLabel={`${p.ticker} closing price with lifecycle events`} series={[{ name: `${p.ticker} close`, color: 'var(--series-1)', points: chart.pts }]}
          markers={chart.markers} xTicks={chart.xTicks} yFormat={v => v.toFixed(2)} xFormat={v => isoOf(v)} />
      </div>
      <div className="grid2">
        <div className="card">
          <h2>P&amp;L decomposition</h2>
          <table><tbody>
            {([['Realised performance', p.realizedPnl], ['Unrealised performance', p.unrealizedPnl], ['Dividends', p.dividends],
              ['Financing settled', p.financingSettled], ['Financing accrued', p.financingAccrued], ['Total', p.totalPnl]] as [string, number][]).map(([k, v]) => (
              <tr key={k}><td>{k}</td><td className={`num ${signClass(v)}`} style={k === 'Total' ? { fontWeight: 600 } : undefined}>{fmtUsd(v, true)}</td></tr>
            ))}
          </tbody></table>
        </div>
        <div className="card">
          <h2>Journal events</h2>
          <p className="desc">The sequenced inputs this contract's state is folded from.</p>
          <table>
            <thead><tr><th className="num">Seq</th><th>Date</th><th>Type</th><th className="num">Qty</th><th className="num">Price</th></tr></thead>
            <tbody>{detail.events.map(e => (
              <tr key={e.seq}><td className="num mono">{e.seq}</td><td>{e.date}</td><td>{e.type}</td>
                <td className="num">{e.qty ? fmtInt(e.qty) : ''}</td><td className="num">{e.type === 'DIVIDEND' ? e.value.toFixed(2) + '/sh' : e.price.toFixed(2)}</td></tr>
            ))}</tbody>
          </table>
        </div>
      </div>
      <div className="card">
        <div className="row" style={{ justifyContent: 'space-between' }}>
          <h2>Derived cash flows</h2>
          <label className="muted" style={{ fontSize: 13 }}><input type="checkbox" checked={showAccruals} onChange={e => setShowAccruals(e.target.checked)} /> show daily financing accruals</label>
        </div>
        <table>
          <thead><tr><th className="num">Seq</th><th>Date</th><th>Type</th><th className="num">Amount</th><th className="num">Qty</th><th className="num">Price</th><th className="num">Strike before</th><th className="num">Rate</th><th className="num">Days</th></tr></thead>
          <tbody>{flows.map((f, i) => (
            <tr key={i}><td className="num mono">{f.seq}</td><td>{f.date}</td><td>{f.type}</td><td className={`num ${signClass(f.amount)}`}>{fmtUsd(f.amount, true)}</td>
              <td className="num">{fmtInt(f.qty)}</td><td className="num">{f.price.toFixed(2)}</td><td className="num">{f.strike.toFixed(2)}</td>
              <td className="num">{f.ratePct && f.type !== 'BOOKED' ? f.ratePct.toFixed(3) + '%' : ''}</td><td className="num">{f.days || ''}</td></tr>
          ))}</tbody>
        </table>
      </div>
    </>
  )
}
