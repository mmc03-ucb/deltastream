# deltastream

**An event-sourced equity swap and CFD lifecycle engine in Java, on a sequenced core stream with deterministic
replay.** It covers booking, daily ACT/360 financing, monthly swap resets, dividends with pass-through, and partial
unwinds. Lifecycle events run in parallel on instrument-partitioned, lock-free single-writer processors. A React
front end shows positions, each contract's lifecycle and live performance. A Claude-powered agent investigates
cash-flow breaks against a counterparty statement and turns plain-English booking requests into trade tickets.

[![CI](https://github.com/mmc03-ucb/deltastream/actions/workflows/ci.yml/badge.svg)](https://github.com/mmc03-ucb/deltastream/actions/workflows/ci.yml)
· Java 21 · Spring Boot 4.2 · React 19 + TypeScript · HdrHistogram · JMH · Anthropic Java SDK · MIT licence

![Performance view](docs/screenshots/performance.png)

## Results

All numbers were measured on one Apple M4 laptop (10 cores: 4 performance, 6 efficiency; macOS; OpenJDK 21.0.13; G1;
4 GB heap). Reproduce them with `scripts/bench.sh`. Raw output is in [`bench-results/`](bench-results/).

**Workload.** 100,000 initial contracts (70 % swaps, 30 % CFDs) on 2,000 underlyings, simulated over 120 business
days. Each day has a rate fix, 400 new trades, about 1 % of contracts unwound, scheduled monthly resets, dividends, a
close for every underlying, and the end-of-day accrual. That is **936,106 sequenced input events** fanning out to
**26.0 M contract-level updates** (marks, accruals, resets, dividends, unwinds).

### Throughput and parallel speed-up (best of 3)

| Configuration | Events / s | Contract updates / s | Wall time | State digest |
|---|---:|---:|---:|---|
| Inline, single thread (baseline) | 1.52 M | 42.3 M | 616 ms | `5914c14c…` |
| 1 partition | 1.57 M | 43.6 M | 597 ms | identical |
| 2 partitions | 3.28 M | 91.2 M | 285 ms | identical |
| 4 partitions | 6.08 M | 169.2 M | 154 ms | identical |
| **8 partitions** | **7.46 M** | **207.5 M** | **126 ms** | identical |
| 4 partitions + memory-mapped journal | 5.64 M | 156.7 M | 166 ms | identical |

* **4.9× speed-up** from 1 to 8 partitions. Scaling is near-linear up to 4 partitions, which matches the 4 performance
  cores. Partitions 5–8 land on efficiency cores and add 23 %.
* Journalling every event to the memory-mapped file (59.9 MB, 64 bytes per event) costs **7 %** of throughput.
* Every configuration produces the **same 64-bit state digest** as the single-threaded baseline. The harness fails
  the run if any digest differs.

### Deterministic replay

Rebuilding all 100k+ contracts from the 936,106-event journal takes **125 ms with 8 partitions (7.49 M events/s)**
and 607 ms with 1. Both reproduce the live engine's digest exactly. Tests also assert digest equality for threaded
engines with 1, 2, 3, 4 and 8 partitions, for replay into 1 and 6 partitions, and check that a torn trailing record is
ignored on recovery.

### Latency (open-loop, coordinated-omission-corrected)

Every event is stamped with its *intended* send time, so queueing behind a slow event counts against the engine.
The flow is intraday (bookings, unwinds, resets, dividends, closes) on 3 busy-spin partitions. Each rate was run 3
times and the run with the median p99.9 is reported.

| Offered load | Achieved | p50 | p90 | p99 | p99.9 (median run) | p99.9 across 3 runs | GCs |
|---|---:|---:|---:|---:|---:|---|---:|
| 100k ev/s | 100k | **375 ns** | 3.1 µs | **5.2 µs** | 42 µs | 7.0 µs – 8.6 ms | 0 |
| 500k ev/s | 500k | **334 ns** | 1.2 µs | **2.4 µs** | 506 µs | 11.5 µs – 1.95 ms | 1 (3 ms) |
| 1M ev/s | 1.0M | 333 ns | 1.8 µs | 58 µs | 989 µs | 0.40 ms – 9.8 ms | 0 |
| 2M ev/s | 2.0M | 334 ns | 245 µs | 894 µs | 1.52 ms | 0.93 ms – 2.22 ms | 0 |

* Median latency is about **⅓ µs at every load**. p99 stays at or below 6.5 µs in all three runs at 100k ev/s.
* p90 is a few µs because a closing price walks every open contract on that underlying (about 150 per name in this
  flow), so heavy events are visible in the distribution rather than averaged away.
* The tail beyond p99.9 moves by three orders of magnitude between identical runs, with zero GCs. These are
  millisecond stalls of spinning threads on a desktop OS with no core isolation. They are reported as measured, not
  trimmed. At 2M ev/s the engine keeps up with the offered rate, but queueing pushes p99 towards 1 ms, which is the
  practical saturation point for this mix on 3 partitions.

### GC-free hot path

* Partition threads allocated **104 bytes in total while applying 20.4 M contract updates** (669,973 events after
  the initial book was loaded). That is 0.0002 bytes per event, measured per thread with
  `ThreadMXBean.getThreadAllocatedBytes`.
* The same steady-state run, including loading the 100,000-contract book, **completes under the Epsilon no-op
  collector in a 768 MB heap**, so it never needs a garbage collection.
* JMH (`-prof gc`), per operation:

| Microbenchmark | Time / op | Allocation / op |
|---|---:|---:|
| Daily financing accrual, fixed-point `long` | **2.9 ns** | 0 B |
| Daily financing accrual, `BigDecimal` | 41.8 ns (14× slower) | 282 B |
| Contract lookup, open-addressing `long` map, 1 M contracts | **1.4 ns** | 0 B |
| Contract lookup, `HashMap<Long, V>`, 1 M contracts | 3.6 ns (2.6× slower) | 24 B (boxing) |

### Break-investigation agent

The demo book is reconciled against a simulated counterparty statement, which has **8 labelled breaks covering 6
root causes**: dividend pass-through, missing cash flow, financing spread, day-count convention (ACT/365 vs ACT/360),
stale reset price, and unwind quantity.

* The offline playbook planner identifies **8/8 root causes** using 3–7 tool calls per break (5.5 on average). CI
  runs this, so the tool surface is tested end to end without an API key.
* The same harness scores Claude (`claude-opus-5-5`) with either prompt variant: run `scripts/agent-eval.sh
  --claude`. **No Claude numbers are reported here**, because no API key was used while building the project.

## What's inside

```
engine/   framework-free core: sequencer, mmap journal, SPSC rings, lifecycle processors, fixed-point math
bench/    load harness (throughput, replay, CO-corrected latency, allocation) + JMH microbenchmarks
server/   Spring Boot API, CQRS projection, demo book, reconciliation, agent tools and planners
ui/       React + TypeScript (Vite); hand-rolled SVG charts; built into the server jar
scripts/  bench.sh, agent-eval.sh, screenshots.sh
docs/     ARCHITECTURE.md, screenshots
```

### Engine design (details in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md))

* **Sequenced core stream.** A single-writer sequencer assigns a global sequence number and appends a fixed
  64-byte record to a memory-mapped journal before any business logic runs. State is never persisted; it is the
  fold of the journal.
* **Partitioned parallelism without locks.** Contracts are partitioned by underlying, so closes and dividends touch
  one partition. Rate fixes and the EOD accrual are broadcast to every partition. Each partition is one thread behind
  a pre-allocated single-producer/single-consumer ring (cache-line-padded sequences, release/acquire ordering, batch
  draining).
* **Determinism by construction.** Integer fixed-point arithmetic, with an overflow-safe `mulDiv` that throws rather
  than wraps. No wall-clock reads or hash-order iteration on the processing path, and deterministic rejections.
* **Data structures.** Open-addressing primitive maps, intrusive per-instrument contract lists, and HdrHistogram
  `SingleWriterRecorder`s for wait-free latency capture.

### Lifecycle coverage

Equity total return swaps and CFDs, long and short: booking; daily ACT/360 financing (long pays benchmark + spread,
short receives benchmark − spread; swaps accrue until reset, CFDs are charged daily); monthly resets that settle
performance and financing and re-strike; dividends (85 % pass-through to long swaps, 100 % to long CFDs, shorts pay
100 %); partial and full unwinds with pro-rata financing; and deterministic rejection of invalid commands. Worked
examples with hand-computed cash flows are in `LifecycleProcessorTest`. A ledger-invariant test checks that every
emitted cash flow reconciles with contract state across a 45-day simulation.

### Agent design

* **Tools, not free text.** Twelve tools: list and get breaks, contract terms, cash flows, journal events, market
  data, rate fixes, a financing what-if recalculator, `load_skill`, a strict-schema `submit_finding` with an enum of
  root causes, instrument list, and `preview_trade`. They are plain Java over the engine, so the Claude planner and
  the offline planner share them exactly.
* **Skills (progressive disclosure).** Desk conventions and investigation playbooks for dividend, financing,
  performance and booking questions live in `server/src/main/resources/skills/`. The model loads one only when it
  needs it, which keeps the cached system prompt small.
* **Prompt optimisation, measured.** `investigator-v1` (one line) and `investigator-v2` (conventions plus a rule that
  a cause counts only when the counterparty figure is reproduced numerically) are scored by the same eval against
  ground-truth labels. The agent's tools cannot see those labels.
* **Human in the loop.** `preview_trade` validates and prices a ticket but never books it. A person confirms it in
  the UI.
* **Claude API.** `claude-opus-5-5` through the Anthropic Java SDK, with adaptive thinking, effort `high`, a cached
  system prompt, and a hand-written tool loop that handles `refusal` and `max_tokens`. With no `ANTHROPIC_API_KEY`
  set, the server switches to the offline planner automatically.

## Screenshots

| Positions | Contract lifecycle |
|---|---|
| ![Positions](docs/screenshots/positions.png) | ![Lifecycle](docs/screenshots/lifecycle.png) |
| **Breaks and agent trace** | **Natural-language booking** |
| ![Breaks](docs/screenshots/breaks.png) | ![Assistant](docs/screenshots/assistant.png) |

## Run it

Requirements: JDK 21, Node 20+. Maven comes with the wrapper.

```bash
cd ui && npm ci && npm run build && cd ..
./mvnw -B verify
java -jar server/target/deltastream-server-0.1.0-SNAPSHOT.jar
```

Then open http://localhost:8080. To use Claude instead of the offline planner, set `ANTHROPIC_API_KEY` before
starting the server. For UI development, run `cd ui && npm run dev` (it proxies `/api` to :8080).

```bash
scripts/bench.sh              # full benchmarks (~4 min), writes bench-results/
scripts/bench.sh --quick      # CI smoke run
scripts/agent-eval.sh         # agent eval with the offline planner
scripts/agent-eval.sh --claude  # also Claude with both prompt variants (billed API calls)
```

## Limitations (honest)

* **It is a model, not a booking system.** Products are simplified: one currency (USD), one overnight benchmark, no
  calendars beyond weekends, no resets on holidays, monthly resets for every swap, no corporate actions beyond cash
  dividends, no margin or collateral, and no fees or withholding by jurisdiction. Tickers and prices are simulated.
* **Single process, single sequencer.** There is no replication, failover or snapshotting. Recovery replays the whole
  journal (which takes 125 ms for 936k events, but grows without bound). `submit` is serialised: API threads queue on
  one lock rather than an MPSC ring.
* **Durability.** Journal appends go to the page cache. `flush()` (msync) runs only on segment rollover and close, so
  a power loss can lose the tail. A production system would group-commit before acknowledging.
* **Queries read processor state directly** after waiting for the partitions to drain. That is fine for a demo, but
  a real read side would be a separate projection fed from the output stream.
* **Partitioning by underlying skews** when one name dominates the flow. A hot-key split or contract-level
  partitioning for single-name events would fix that.
* **Latency was measured on a laptop**, not an isolated, core-pinned Linux host. macOS cannot pin threads, and the
  tail (p99.9 and above) moves a lot between runs, so the per-run spread is reported alongside the median. Throughput
  scaling flattens past the 4 performance cores.
* **No Claude accuracy numbers.** The eval harness and both prompt variants exist, but every reported agent number is
  from the offline playbook. That planner was written by hand for these six root causes, so 8/8 shows the tools are
  sufficient, not that the playbook generalises.
* **The JMH runs use 1 fork and 5 iterations.** Treat the microbenchmark figures as indicative.

## Licence

MIT. See [LICENSE](LICENSE).
