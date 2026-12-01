import { useEffect, useMemo, useState } from 'react'
import { api, type Position } from '../api'
import { fmtInt, fmtUsd, signClass } from '../format'

type Key = keyof Position
const COLS: { key: Key; label: string; num?: boolean; money?: boolean }[] = [
  { key: 'contractId', label: 'ID', num: true }, { key: 'accountId', label: 'Acct', num: true },
  { key: 'ticker', label: 'Underlying' }, { key: 'product', label: 'Product' }, { key: 'side', label: 'Side' },
  { key: 'status', label: 'Status' }, { key: 'qty', label: 'Open qty', num: true },
  { key: 'strike', label: 'Strike', num: true }, { key: 'lastPrice', label: 'Last', num: true },
  { key: 'notional', label: 'Notional', num: true, money: true }, { key: 'unrealizedPnl', label: 'Unrealised', num: true, money: true },
  { key: 'realizedPnl', label: 'Realised', num: true, money: true }, { key: 'dividends', label: 'Dividends', num: true, money: true },
  { key: 'financingSettled', label: 'Fin. settled', num: true, money: true }, { key: 'financingAccrued', label: 'Fin. accrued', num: true, money: true },
  { key: 'totalPnl', label: 'Total P&L', num: true, money: true }, { key: 'resets', label: 'Resets', num: true },
]

export function Blotter({ version, onOpen }: { version: number; onOpen: (id: number) => void }) {
  const [rows, setRows] = useState<Position[]>([])
  const [sort, setSort] = useState<{ key: Key; dir: 1 | -1 }>({ key: 'contractId', dir: 1 })
  const [filter, setFilter] = useState('')
  useEffect(() => { api.positions().then(setRows) }, [version])
  const shown = useMemo(() => rows
    .filter(r => !filter || `${r.ticker} ${r.product} ${r.side} ${r.status} ${r.accountId}`.toLowerCase().includes(filter.toLowerCase()))
    .sort((a, b) => (a[sort.key] > b[sort.key] ? 1 : a[sort.key] < b[sort.key] ? -1 : 0) * sort.dir), [rows, sort, filter])
  return (
    <div className="card">
      <div className="row" style={{ justifyContent: 'space-between' }}>
        <div>
          <h2>Positions</h2>
          <p className="desc">Each row is the folded state of one contract's events, owned by the partition of its underlying. Click a row for its lifecycle.</p>
        </div>
        <input placeholder="Filter: NOVA, CFD, SHORT, 104…" value={filter} onChange={e => setFilter(e.target.value)} />
      </div>
      <div style={{ overflowX: 'auto' }}>
        <table>
          <thead><tr>{COLS.map(c => (
            <th key={c.key} className={c.num ? 'num' : ''} onClick={() => setSort(s => ({ key: c.key, dir: s.key === c.key ? (-s.dir as 1 | -1) : 1 }))}>
              {c.label}{sort.key === c.key ? (sort.dir > 0 ? ' ▲' : ' ▼') : ''}
            </th>))}</tr></thead>
          <tbody>
            {shown.map(r => (
              <tr key={r.contractId} className="clickable" onClick={() => onOpen(r.contractId)}>
                {COLS.map(c => {
                  const v = r[c.key]
                  if (c.key === 'status') return <td key={c.key}><span className={`pill ${v === 'OPEN' ? 'open' : ''}`}>{String(v)}</span></td>
                  if (c.money) return <td key={c.key} className={`num ${String(c.key).includes('Pnl') ? signClass(v as number) : ''}`}>{fmtUsd(v as number)}</td>
                  if (c.key === 'strike' || c.key === 'lastPrice') return <td key={c.key} className="num">{(v as number).toFixed(2)}</td>
                  if (c.num) return <td key={c.key} className="num">{fmtInt(v as number)}</td>
                  return <td key={c.key}>{String(v).replace('EQUITY_SWAP', 'Swap')}</td>
                })}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  )
}
