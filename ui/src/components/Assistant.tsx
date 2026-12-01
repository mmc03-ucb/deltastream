import { useEffect, useState } from 'react'
import { api, type Trace } from '../api'
import { fmtUsd } from '../format'

interface Msg { role: 'user' | 'agent'; text: string; trace?: Trace; booked?: string }

const EXAMPLES = ['Buy 12,500 NOVA swap at 40bp for account 104', 'Sell 3k SAGE CFD at 75bp for account 102', 'Show breaks']

export function Assistant({ onBooked }: { onBooked: () => void }) {
  const [msgs, setMsgs] = useState<Msg[]>([])
  const [input, setInput] = useState(EXAMPLES[0])
  const [busy, setBusy] = useState(false)

  const send = async (text: string) => {
    if (!text.trim()) return
    setMsgs(m => [...m, { role: 'user', text }]); setBusy(true); setInput('')
    try {
      const t = await api.chat(text)
      setMsgs(m => [...m, { role: 'agent', text: t.answer ?? '', trace: t }])
    } catch (e) { setMsgs(m => [...m, { role: 'agent', text: String(e) }]) }
    setBusy(false)
  }

  useEffect(() => { if (location.hash === '#assistant/demo') send(EXAMPLES[0]) }, [])

  const confirm = async (i: number) => {
    const t = msgs[i].trace?.ticket
    if (!t) return
    const r = await api.book(t)
    setMsgs(m => m.map((x, j) => (j === i ? { ...x, booked: `Booked as contract #${r.contractId} (journal seq ${r.seq})` } : x)))
    onBooked()
  }

  return (
    <div className="card">
      <h2>Desk assistant</h2>
      <p className="desc">Natural-language booking: the agent turns a request into a validated, priced ticket with the preview_trade tool. Nothing is booked until a person confirms it here.</p>
      {msgs.map((m, i) => (
        <div key={i}>
          <div className={`msg ${m.role}`}>{m.text}</div>
          {m.trace?.ticket && (
            <div className="ticket">
              <div><b>{String(m.trace.ticket.side)} {Number(m.trace.ticket.quantity).toLocaleString()} {String(m.trace.ticket.ticker)}</b> {String(m.trace.ticket.product) === 'CFD' ? 'CFD' : 'equity swap'} @ {Number(m.trace.ticket.price).toFixed(2)} · spread {String(m.trace.ticket.spread_bps)}bp · account {String(m.trace.ticket.account_id)}</div>
              <div className="muted">Notional {fmtUsd(Number(m.trace.ticket.notional_usd))} · indicative financing {Number(m.trace.ticket.indicative_financing_rate_pct).toFixed(3)}%</div>
              <div className="row" style={{ marginTop: 8 }}>
                {m.booked ? <span className="pill status-ok">{m.booked}</span> : <button className="btn" onClick={() => confirm(i)}>Confirm &amp; book</button>}
              </div>
            </div>
          )}
        </div>
      ))}
      <div className="row" style={{ marginTop: 8 }}>
        {EXAMPLES.map(e => <button key={e} className="btn ghost" onClick={() => setInput(e)}>{e}</button>)}
      </div>
      <div className="row" style={{ marginTop: 8 }}>
        <textarea value={input} onChange={e => setInput(e.target.value)} onKeyDown={e => { if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); send(input) } }} />
        <button className="btn" disabled={busy} onClick={() => send(input)}>{busy ? 'Thinking…' : 'Send'}</button>
      </div>
    </div>
  )
}
