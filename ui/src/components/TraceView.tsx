import type { Trace } from '../api'

export function TraceView({ trace }: { trace: Trace }) {
  return (
    <div className="card">
      <h2>Agent trace</h2>
      <p className="desc">
        {trace.planner === 'claude' ? `Claude (${trace.model})` : 'Offline playbook planner (no API key configured)'} · {trace.toolCalls} tool calls · {trace.millis} ms
        {trace.inputTokens ? ` · ${trace.inputTokens} input / ${trace.outputTokens} output tokens` : ''} · stop: {trace.stopReason}
      </p>
      {trace.finding && (
        <div className="finding" style={{ marginBottom: 12 }}>
          <div className="cause">{trace.finding.rootCause.replaceAll('_', ' ')} <span className="muted" style={{ fontWeight: 400, fontSize: 12 }}>confidence {(trace.finding.confidence * 100).toFixed(0)}%</span></div>
          <div>{trace.finding.explanation}</div>
          <div className="muted" style={{ marginTop: 4 }}>Action: {trace.finding.recommendedAction}</div>
        </div>
      )}
      <div className="trace">
        {trace.steps.map((s, i) => (
          <div key={i} className="step">
            {s.kind === 'tool_call'
              ? <><span className="muted">{i + 1}.</span> <span className="tool">{s.tool}</span><span className="muted">({JSON.stringify(s.input)})</span>
                <pre>{JSON.stringify(s.output, null, 1).slice(0, 1500)}</pre></>
              : <><span className="muted">{i + 1}. model</span><pre>{s.text}</pre></>}
          </div>
        ))}
      </div>
    </div>
  )
}
