import { useEffect, useState } from 'react'
import { api, type BenchResults, type Metrics, type Replay } from '../api'
import { BarChart } from '../charts/BarChart'
import { LineChart } from '../charts/LineChart'
import { fmtCompact, fmtInt, fmtNanos } from '../format'

const SERIES = ['var(--series-1)', 'var(--series-2)', 'var(--series-3)', 'var(--series-4)']
const PCT_TICKS = [50, 90, 99, 99.9, 99.99, 99.999]
const xOf = (p: number) => 1 / (1 - p / 100) // HdrHistogram-style percentile axis

export function Performance() {
  const [bench, setBench] = useState<BenchResults | null>(null)
  const [metrics, setMetrics] = useState<Metrics | null>(null)
  const [replay, setReplay] = useState<Replay | null>(null)
  const [load, setLoad] = useState<Awaited<ReturnType<typeof api.loadtest>> | null>(null)
  const [busy, setBusy] = useState('')
  useEffect(() => { api.bench().then(setBench); api.metrics().then(setMetrics) }, [])

  const runs = bench?.throughput?.runs ?? []
  const lat = bench?.latency?.runs ?? []
  const best = runs.reduce((a, r) => (r.eventsPerSec > (a?.eventsPerSec ?? 0) ? r : a), runs[0])
  const inline = runs.find(r => r.partitions === 0)

  return (
    <>
      <div className="kpis" style={{ marginBottom: 16 }}>
        <Tile label="Peak throughput" value={best ? fmtCompact(best.eventsPerSec) + ' ev/s' : '–'} note={best ? `${best.name}` : ''} />
        <Tile label="Contract updates / s" value={best ? fmtCompact(best.updatesPerSec) : '–'} note="marks, accruals, resets…" />
        <Tile label="Parallel speed-up" value={best && inline ? (best.eventsPerSec / inline.eventsPerSec).toFixed(1) + '×' : '–'} note="vs single-threaded inline" />
        <Tile label="p99 @ 500k ev/s" value={lat[1] ? fmtNanos(lat[1].p99) : lat[0] ? fmtNanos(lat[0].p99) : '–'} note="open-loop, CO-corrected" />
        <Tile label="Steady-state allocation" value={bench?.allocation ? bench.allocation.bytesPerEvent.toFixed(3) + ' B/ev' : '–'} note={bench?.allocation ? `${fmtCompact(bench.allocation.contractUpdates)} updates measured` : ''} />
        <Tile label="Replay determinism" value={bench?.replay?.matchesLive ? 'digest match' : '–'} note={bench?.replay ? `${fmtCompact(bench.replay.runs[bench.replay.runs.length - 1].eventsPerSec)} ev/s replay` : ''} />
      </div>

      <div className="card">
        <h2>Throughput by partition count</h2>
        <p className="desc">
          Full lifecycle simulation: {bench?.throughput ? `${fmtInt(bench.throughput.params.initialContracts)} initial contracts on ${fmtInt(bench.throughput.params.instruments)} underlyings over ${bench.throughput.params.businessDays} business days` : '…'} ({runs[0] ? fmtInt(runs[0].events) : ''} sequenced events). Every run must produce the same state digest as the single-threaded baseline. {bench?.environment && `Measured on ${bench.environment.cpus} cores, ${bench.environment.java}.`}
        </p>
        {runs.length > 0 && <BarChart ariaLabel="Events per second by configuration" format={v => fmtCompact(v) + ' ev/s'}
          bars={runs.map(r => ({ label: r.name, value: r.eventsPerSec, note: `${fmtCompact(r.updatesPerSec)} contract updates/s · ${r.millis.toFixed(0)} ms · digest ${r.digest.slice(0, 8)}` }))} />}
      </div>

      <div className="card">
        <h2>Latency by percentile at fixed offered load</h2>
        <p className="desc">Submit → processed, measured from each event's intended send time so queueing is counted (no coordinated omission). {bench?.latency?.partitions ?? ''} busy-spin partitions; intraday flow without EOD batches; the median-p99.9 run of 3 is shown. No GCs ran in these runs except one 3 ms young collection; the multi-millisecond tails are OS scheduling stalls on a laptop without core isolation.</p>
        <div className="legend">{lat.map((r, i) => <span key={i}><span className="swatch" style={{ background: SERIES[i] }} />{fmtCompact(r.targetRate)} ev/s</span>)}</div>
        {lat.length > 0 && <LineChart ariaLabel="Latency percentile distribution" logX logY directLabels height={300}
          series={lat.slice(0, 4).map((r, i) => ({ name: fmtCompact(r.targetRate) + '/s', color: SERIES[i], points: r.percentiles.filter(([p]) => p >= 50 && p < 100).map(([p, v]) => ({ x: xOf(p), y: Math.max(v, 1) })) }))}
          xTicks={PCT_TICKS.map(p => ({ x: xOf(p), label: p + '%' }))} yFormat={fmtNanos} xFormat={x => (100 - 100 / x).toFixed(3).replace(/\.?0+$/, '') + 'th pct'} />}
        <table style={{ marginTop: 12 }}>
          <thead><tr><th>Offered load</th><th className="num">Achieved</th><th className="num">p50</th><th className="num">p90</th><th className="num">p99</th><th className="num">p99.9</th><th className="num">max</th><th className="num">GCs</th></tr></thead>
          <tbody>{lat.map(r => (
            <tr key={r.targetRate}><td>{fmtInt(r.targetRate)} ev/s</td><td className="num">{fmtInt(r.achievedRate)}</td><td className="num">{fmtNanos(r.p50)}</td><td className="num">{fmtNanos(r.p90)}</td><td className="num">{fmtNanos(r.p99)}</td><td className="num">{fmtNanos(r.p999)}</td><td className="num">{fmtNanos(r.max)}</td><td className="num">{r.gcCollections ?? '–'}</td></tr>
          ))}</tbody>
        </table>
      </div>

      <div className="grid2">
        <div className="card">
          <h2>Live engine</h2>
          <p className="desc">The demo book's engine: events processed per partition and submit→processed latency since start.</p>
          {metrics && <>
            <BarChart ariaLabel="Events processed per partition" format={fmtInt}
              bars={metrics.engine.processedPerPartition.map((v, i) => ({ label: `partition ${i}`, value: v }))} />
            <p className="muted" style={{ fontSize: 13 }}>p50 {fmtNanos(metrics.engine.latency.p50)} · p99 {fmtNanos(metrics.engine.latency.p99)} · p99.9 {fmtNanos(metrics.engine.latency.p999)} over {fmtInt(metrics.engine.latency.count)} dispatches · {fmtInt(metrics.engine.contractUpdates)} contract updates · {metrics.engine.rejected} rejected</p>
          </>}
        </div>
        <div className="card">
          <h2>Try it</h2>
          <p className="desc">Replay rebuilds every contract from the journal in a fresh engine with a different partition count and compares state digests. The load test runs a 50k-contract simulation on a separate engine.</p>
          <div className="row">
            <button className="btn" disabled={!!busy} onClick={async () => { setBusy('replay'); setReplay(await api.replay(8)); setBusy('') }}>Replay journal (8 partitions)</button>
            <button className="btn ghost" disabled={!!busy} onClick={async () => { setBusy('load'); setLoad(await api.loadtest()); setBusy('') }}>{busy === 'load' ? 'Running…' : 'Run load test'}</button>
          </div>
          {replay && <p style={{ fontSize: 13 }}>
            <span className={`pill ${replay.matches ? 'status-ok' : ''}`}>{replay.matches ? 'digests match' : 'MISMATCH'}</span>{' '}
            {fmtInt(replay.events)} events in {replay.millis.toFixed(1)} ms · live <span className="mono">{replay.liveDigest}</span> · replay <span className="mono">{replay.replayDigest}</span>
          </p>}
          {load && <table><thead><tr><th>Partitions</th><th className="num">Events/s</th><th className="num">Updates/s</th><th className="num">p99</th></tr></thead>
            <tbody>{load.map(r => <tr key={r.partitions}><td>{r.partitions}</td><td className="num">{fmtCompact(r.eventsPerSec)}</td><td className="num">{fmtCompact(r.updatesPerSec)}</td><td className="num">{r.p99Micros.toFixed(0)} µs</td></tr>)}</tbody></table>}
        </div>
      </div>
    </>
  )
}

function Tile({ label, value, note }: { label: string; value: string; note?: string }) {
  return <div className="kpi"><div className="label">{label}</div><div className="value">{value}</div>{note && <div className="note">{note}</div>}</div>
}
