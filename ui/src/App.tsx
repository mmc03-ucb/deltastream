import { useCallback, useEffect, useState } from 'react'
import { api, type Summary } from './api'
import { fmtCompact, fmtInt, fmtUsd, signClass } from './format'
import { Blotter } from './components/Blotter'
import { ContractView } from './components/ContractView'
import { Performance } from './components/Performance'
import { Breaks } from './components/Breaks'
import { Assistant } from './components/Assistant'

type Tab = 'blotter' | 'contract' | 'performance' | 'breaks' | 'assistant'
const TABS: Record<Tab, string> = {
  blotter: 'Positions', contract: 'Lifecycle', performance: 'Performance', breaks: 'Breaks & agent', assistant: 'Assistant',
}

export function App() {
  const [tab, setTab] = useState<Tab>(() => {
    const t = location.hash.slice(1).split('/')[0] as Tab
    return t in TABS ? t : 'blotter'
  })
  const [contractId, setContractId] = useState<number | null>(() => Number(location.hash.split('/')[1]) || null)
  const [summary, setSummary] = useState<Summary | null>(null)
  const [version, setVersion] = useState(0)
  const refresh = useCallback(() => setVersion(v => v + 1), [])

  useEffect(() => { api.summary().then(setSummary).catch(() => setSummary(null)) }, [version])
  useEffect(() => {
    if (location.hash.slice(1).split('/')[0] === tab && tab !== 'contract') return
    location.hash = contractId && tab === 'contract' ? `contract/${contractId}` : tab
  }, [tab, contractId])
  useEffect(() => {
    const onHash = () => {
      const [t, id] = location.hash.slice(1).split('/')
      if (t in TABS) setTab(t as Tab)
      if (Number(id)) setContractId(Number(id))
    }
    window.addEventListener('hashchange', onHash)
    return () => window.removeEventListener('hashchange', onHash)
  }, [])

  const open = (id: number) => { setContractId(id); setTab('contract') }

  return (
    <div className="app">
      <header className="top">
        <div>
          <h1>deltastream</h1>
          <div className="sub">Event-sourced equity swap &amp; CFD lifecycle engine · sequenced core stream · deterministic replay</div>
        </div>
        <div className="row">
          {summary && <span className="sub">Business date {summary.businessDate} · benchmark fix {summary.benchmarkRatePct.toFixed(3)}%</span>}
          <button className="btn ghost" onClick={async () => { await api.eod(); refresh() }}>Run next EOD</button>
        </div>
      </header>
      {summary && (
        <div className="kpis">
          <Kpi label="Open contracts" value={fmtInt(summary.open)} note={`${summary.contracts} booked`} />
          <Kpi label="Gross exposure" value={'$' + fmtCompact(summary.grossExposure)} note={`net $${fmtCompact(summary.netExposure)}`} />
          <Kpi label="Client P&L (total)" value={fmtUsd(summary.totalPnl)} cls={signClass(summary.totalPnl)} note="realised + unrealised + carry" />
          <Kpi label="Financing" value={fmtUsd(summary.financing)} note={`dividends ${fmtUsd(summary.dividends)}`} />
          <Kpi label="Journal" value={'#' + fmtInt(summary.lastSequence)} note={`${(summary.journalBytes / 1024).toFixed(0)} KiB · ${summary.partitions} partitions`} />
          <Kpi label="State digest" value={summary.digest.slice(0, 8)} note="replay must reproduce it" mono />
          <Kpi label="Open breaks" value={String(summary.openBreaks)} note={`agent: ${summary.agent.active}`} />
        </div>
      )}
      <nav className="tabs">
        {(Object.keys(TABS) as Tab[]).map(t => (
          <button key={t} className={tab === t ? 'active' : ''} onClick={() => setTab(t)}>{TABS[t]}</button>
        ))}
      </nav>
      {tab === 'blotter' && <Blotter version={version} onOpen={open} />}
      {tab === 'contract' && <ContractView id={contractId} version={version} onPick={setContractId} />}
      {tab === 'performance' && <Performance />}
      {tab === 'breaks' && <Breaks onChange={refresh} onOpen={open} />}
      {tab === 'assistant' && <Assistant onBooked={refresh} />}
    </div>
  )
}

function Kpi({ label, value, note, cls, mono }: { label: string; value: string; note?: string; cls?: string; mono?: boolean }) {
  return (
    <div className="kpi">
      <div className="label">{label}</div>
      <div className={`value ${cls ?? ''} ${mono ? 'mono' : ''}`} style={mono ? { fontSize: 20 } : undefined}>{value}</div>
      {note && <div className="note">{note}</div>}
    </div>
  )
}
