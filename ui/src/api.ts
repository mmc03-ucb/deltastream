export interface Position {
  contractId: number; accountId: number; ticker: string; product: string; side: string; status: string
  qty: number; entryPrice: number; strike: number; lastPrice: number; notional: number
  unrealizedPnl: number; realizedPnl: number; dividends: number; financingSettled: number
  financingAccrued: number; totalPnl: number; resets: number; spreadBps: number
  tradeDate: string; lastResetDate: string; lastSeq: number
}
export interface Summary {
  contracts: number; open: number; grossExposure: number; netExposure: number; totalPnl: number
  financing: number; dividends: number; lastSequence: number; digest: string; journalBytes: number
  businessDate: string; benchmarkRatePct: number; openBreaks: number; partitions: number
  agent: { mode: string; active: string; apiKeyConfigured: boolean }
}
export interface CashFlow { seq: number; date: string; type: string; amount: number; qty: number; price: number; strike: number; notional: number; ratePct: number; days: number }
export interface JournalEvent { seq: number; date: string; type: string; qty: number; price: number; value: number }
export interface ContractDetail { position: Position; cashflows: CashFlow[]; events: JournalEvent[]; prices: { date: string; close: number }[] }
export interface Finding { breakId: string; rootCause: string; explanation: string; recommendedAction: string; confidence: number; investigator: string }
export interface Break { id: string; contractId: number; ticker: string; product: string; side: string; date: string; type: string; ours: number; theirs: number; difference: number; status: string; finding: Finding | null }
export interface Step { kind: string; tool: string | null; input: unknown; output: unknown; text: string | null; millis: number }
export interface Trace {
  planner: string; model: string; steps: Step[]; finding: Finding | null; ticket: Record<string, unknown> | null
  answer: string | null; stopReason: string; toolCalls: number; inputTokens: number; outputTokens: number; millis: number
}
export interface EvalReport { planner: string; promptVariant: string | null; cases: number; correct: number; accuracy: number; meanToolCalls: number; inputTokens: number; outputTokens: number; results: { breakId: string; type: string; expected: string; predicted: string; correct: boolean; toolCalls: number }[] }
export interface Latency { count: number; mean: number; p50: number; p90: number; p99: number; p999: number; p9999: number; max: number }
export interface Metrics { engine: { partitions: number; lastSequence: number; contractUpdates: number; rejected: number; processedPerPartition: number[]; latency: Latency; digest: string; journalBytes: number }; jvm: Record<string, unknown> }
export interface Replay { events: number; partitions: number; millis: number; eventsPerSec: number; liveDigest: string; replayDigest: string; matches: boolean }

async function call<T>(path: string, init?: RequestInit): Promise<T> {
  const res = await fetch(path, { headers: { 'Content-Type': 'application/json' }, ...init })
  const body = await res.json()
  if (!res.ok) throw new Error(body?.error ?? res.statusText)
  return body as T
}
const post = <T,>(path: string, body?: unknown) => call<T>(path, { method: 'POST', body: body === undefined ? undefined : JSON.stringify(body) })

export const api = {
  summary: () => call<Summary>('/api/summary'),
  positions: () => call<Position[]>('/api/positions'),
  contract: (id: number) => call<ContractDetail>(`/api/contracts/${id}`),
  breaks: () => call<Break[]>('/api/breaks'),
  metrics: () => call<Metrics>('/api/metrics'),
  bench: () => call<BenchResults>('/api/bench'),
  replay: (p: number) => post<Replay>(`/api/replay?partitions=${p}`),
  eod: () => post<{ businessDate: string; events: number; millis: number }>('/api/eod'),
  loadtest: () => post<{ partitions: number; events: number; contractUpdates: number; eventsPerSec: number; updatesPerSec: number; p99Micros: number }[]>('/api/loadtest?contracts=50000&days=20'),
  investigate: (id: string) => post<Trace>(`/api/agent/investigate/${id}`),
  evaluate: () => post<EvalReport>('/api/agent/eval?planner='),
  chat: (message: string) => post<Trace>('/api/agent/chat', { message }),
  book: (t: Record<string, unknown>) => post<{ contractId: number; seq: number }>('/api/trades', {
    ticker: t.ticker, side: t.side, quantity: t.quantity, product: t.product, spreadBps: t.spread_bps, accountId: t.account_id, price: t.price,
  }),
}

export interface BenchRun { name: string; partitions: number; journal: boolean; events: number; contractUpdates: number; millis: number; eventsPerSec: number; updatesPerSec: number; digest: string; digestMatchesBaseline: boolean }
export interface LatencyRun { targetRate: number; achievedRate: number; events: number; p50: number; p90: number; p99: number; p999: number; p9999: number; max: number; percentiles: [number, number][]; gcCollections?: number }
export interface BenchResults {
  generatedAt?: string
  environment?: { java: string; os: string; cpus: number; gc: string[] }
  throughput?: { params: Record<string, number>; runs: BenchRun[] }
  replay?: { runs: { partitions: number; events: number; millis: number; eventsPerSec: number; digest: string }[]; matchesLive: boolean }
  latency?: { partitions: number; runs: LatencyRun[] }
  allocation?: { events: number; contractUpdates: number; partitionThreadBytes: number; bytesPerEvent: number }
  journalBytes?: number
}
