# Architecture

deltastream follows the "sequenced core stream" pattern used by low-latency trading systems: every input is given a
global sequence number and written to a journal *before* any business logic runs, and business logic is a set of
deterministic, single-threaded state machines. State is never persisted. It is rebuilt by replaying the journal.

```
                       ┌────────────────────────── engine (framework-free Java) ──────────────────────────┐
 REST / UI / agent     │                                                                                   │
 ───────────────► submit(Event) ─► Sequencer ─► MappedJournal.append (64-byte record, seq written last)   │
                       │              │                                                                     │
                       │              │ route                                                               │
                       │              ├── instrument-scoped (book, close, dividend) ─► partition[inst % N] │
                       │              ├── contract-scoped (reset, unwind) ─► partition owning the contract │
                       │              └── broadcast (rate fix, EOD accrual) ─► every partition             │
                       │                                                                                   │
                       │  partition k:  SPSC ring (pre-allocated slots) ─► LifecycleProcessor (1 thread)   │
                       │                owns its contracts; no locks; emits effects to LifecycleListener   │
                       └───────────────────────────────────────────────────────────────────────────────────┘
                                                      │ effects
                                                      ▼
                       Projection (CQRS read side: per-contract cash flows) ─► API, recon, agent tools
```

## Why partition by instrument

Market data and corporate actions are per underlying. Partitioning contracts by underlying makes a closing price or a
dividend a single-partition event that walks an intrusive per-instrument list. Only two event types fan out to every
partition: the benchmark rate fix and the end-of-day accrual tick, a handful per day. The cost is skew: a very hot
underlying lands on one thread (see Limitations in the README).

## Determinism

* Contracts never interact, and each contract is owned by exactly one partition, which applies its events in
  sequence order. The interleaving *between* partitions therefore cannot change any contract's state.
* All arithmetic is integer fixed point (`Fixed`): prices and money in 1e-6 units, rates in 1e-8 units. `mulDiv`
  splits `a = q·c + r` so `notional × rate / scale` never overflows and rounds half away from zero; it throws instead
  of wrapping. No floating point, no wall-clock reads and no hash-order iteration on the processing path.
* Rejections (unknown contract, over-unwind, reset of a CFD…) are decided by the processor from the sequenced input,
  so replay reproduces them too.
* `StateDigest` hashes every contract field in contract-id order. Tests assert that the threaded engine with
  1/2/3/4/8 partitions gives the same digest as the single-threaded baseline, and that replaying the journal into a
  different partition count reproduces the live digest.

## Allocation-free hot path

* Ring slots are pre-allocated `Event` flyweights; the producer copies fields into a slot (Disruptor style).
* Contracts are found through an open-addressing `long → object` map (no boxing), and instrument lists are intrusive
  links on `ContractState`, so marks and dividends iterate without iterators.
* Latency is recorded into HdrHistogram `SingleWriterRecorder`s (wait-free, allocation-free); a reader thread swaps
  interval histograms out.
* The journal writes with absolute `ByteBuffer` puts into a mapped segment.
* Booking a contract allocates its `ContractState` (and may grow maps). Everything after that does not; the bench
  measures this per thread with `ThreadMXBean.getThreadAllocatedBytes`, and the steady-state run also completes under
  the Epsilon (no-op) collector.

## Journal format

Header (64 bytes: magic `DSJ1`, version, record size) followed by fixed 64-byte little-endian records. Fixed-size
records make the file seekable by sequence number. The sequence field is written last and acts as a commit marker:
after a crash, a torn record has `seq = 0` (or breaks the `previous + 1` chain) and recovery truncates there.
`flush()` forces the mapped segment; appends themselves are page-cache stores with no system call.

## Lifecycle rules (client's point of view)

| Event | Equity swap | CFD |
|---|---|---|
| Booking | strike = trade price | same |
| Daily accrual (ACT/360) | long pays benchmark + spread, short receives benchmark − spread; accrues until reset | same rate, but charged (settled) daily |
| Monthly reset | performance `qty × (P − strike)` and accrued financing settle; strike := P | rejected |
| Dividend (ex-date) | long receives 85 % of gross, short pays 100 % | long receives 100 %, short pays 100 % |
| Partial unwind | performance on closed qty, pro-rata share of accrued financing settles | performance on closed qty |

## Agent

The agent's tools (`AgentTools`) are plain Java over the engine, projection, journal and recon. Two planners drive
them:

* `ClaudePlanner` uses the Claude Messages API (`claude-opus-5-5`, adaptive thinking, effort `high`) with a manual
  tool loop. The system prompt and tools are stable and marked for prompt caching; domain playbooks are separate
  *skills* fetched with `load_skill` only when needed. `submit_finding` is a strict-schema tool with an enum of root
  causes, so the outcome is machine-checkable.
* `MockPlanner` is a deterministic playbook over the same tools. It needs no network, which keeps tests and CI
  hermetic, and it is the baseline the model is evaluated against.

`AgentService.evaluate` runs a planner over every break and scores root-cause accuracy against labels that were
injected into the counterparty statement. The labels are never reachable through the agent's tools. Prompt variants
live in `server/src/main/resources/prompts/` (`investigator-v1` minimal, `investigator-v2` with conventions and a
verification requirement) so they can be compared with the same harness.
