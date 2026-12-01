import { useEffect, useState } from 'react'
import { api, type Break, type EvalReport, type Trace } from '../api'
import { fmtUsd } from '../format'
import { TraceView } from './TraceView'

export function Breaks({ onChange, onOpen }: { onChange: () => void; onOpen: (id: number) => void }) {
  const [breaks, setBreaks] = useState<Break[]>([])
  const [selected, setSelected] = useState<string | null>(null)
  const [trace, setTrace] = useState<Trace | null>(null)
  const [report, setReport] = useState<EvalReport | null>(null)
  const [busy, setBusy] = useState('')
  const [error, setError] = useState('')
  const load = () => api.breaks().then(setBreaks)
  useEffect(() => {
    load()
    const deepLink = location.hash.split('/')[1] // #breaks/BRK-002 opens with that investigation
    if (deepLink?.startsWith('BRK-')) investigate(deepLink)
  }, [])

  const investigate = async (id: string) => {
    setSelected(id); setTrace(null); setBusy(id); setError('')
    try { setTrace(await api.investigate(id)); await load(); onChange() } catch (e) { setError(String(e)) }
    setBusy('')
  }

  return (
    <>
      <div className="card">
        <div className="row" style={{ justifyContent: 'space-between' }}>
          <div>
            <h2>Reconciliation breaks vs counterparty statement</h2>
            <p className="desc">Settled resets, unwinds and dividends compared line by line with the counterparty's statement (cent tolerance). The agent investigates a break with read-only tools over the journal, the cash-flow projection, market data and a financing what-if calculator, then records a root cause.</p>
          </div>
          <button className="btn ghost" disabled={!!busy} onClick={async () => { setBusy('eval'); setReport(await api.evaluate()); await load(); setBusy('') }}>
            {busy === 'eval' ? 'Evaluating…' : 'Run eval on all breaks'}
          </button>
        </div>
        <table>
          <thead><tr><th>Break</th><th>Contract</th><th>Product</th><th>Value date</th><th>Cash flow</th><th className="num">Ours</th><th className="num">Counterparty</th><th className="num">Difference</th><th>Status</th><th>Root cause</th><th></th></tr></thead>
          <tbody>{breaks.map(b => (
            <tr key={b.id} style={selected === b.id ? { background: 'var(--surface-2)' } : undefined}>
              <td className="mono">{b.id}</td>
              <td><a href="#" onClick={e => { e.preventDefault(); onOpen(b.contractId) }} style={{ color: 'var(--series-1)' }}>#{b.contractId} {b.ticker}</a></td>
              <td>{b.product === 'CFD' ? 'CFD' : 'Swap'} {b.side.toLowerCase()}</td>
              <td>{b.date}</td><td>{b.type}</td>
              <td className="num">{fmtUsd(b.ours, true)}</td><td className="num">{fmtUsd(b.theirs, true)}</td><td className="num">{fmtUsd(b.difference, true)}</td>
              <td><span className={`pill ${b.status === 'OPEN' ? 'status-open' : 'status-ok'}`}>{b.status}</span></td>
              <td>{b.finding?.rootCause ?? ''}</td>
              <td><button className="btn" disabled={!!busy} onClick={() => investigate(b.id)}>{busy === b.id ? 'Investigating…' : 'Investigate'}</button></td>
            </tr>
          ))}</tbody>
        </table>
        {error && <p className="err">{error}</p>}
      </div>
      {report && (
        <div className="card">
          <h2>Eval: {report.correct}/{report.cases} root causes correct ({(report.accuracy * 100).toFixed(0)}%)</h2>
          <p className="desc">Planner {report.planner}{report.promptVariant ? `, prompt ${report.promptVariant}` : ''} · mean {report.meanToolCalls.toFixed(1)} tool calls per break{report.inputTokens ? ` · ${report.inputTokens} input / ${report.outputTokens} output tokens` : ''}. Ground truth comes from the labelled breaks injected into the statement and is never visible to the agent's tools.</p>
          <table><thead><tr><th>Break</th><th>Cash flow</th><th>Expected</th><th>Predicted</th><th className="num">Tool calls</th></tr></thead>
            <tbody>{report.results.map(r => <tr key={r.breakId}><td className="mono">{r.breakId}</td><td>{r.type}</td><td>{r.expected}</td><td>{r.correct ? '✓ ' : '✗ '}{r.predicted}</td><td className="num">{r.toolCalls}</td></tr>)}</tbody></table>
        </div>
      )}
      {trace && <TraceView trace={trace} />}
    </>
  )
}
