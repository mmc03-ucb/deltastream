package io.deltastream.engine.core;

import io.deltastream.engine.journal.EventLog;
import io.deltastream.engine.metrics.LatencyStats;
import io.deltastream.engine.model.Event;
import io.deltastream.engine.model.EventType;
import io.deltastream.engine.util.LongIntHashMap;
import org.HdrHistogram.Histogram;
import org.HdrHistogram.SingleWriterRecorder;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

/**
 * The sequencer plus N lifecycle partitions.
 *
 * <pre>
 *  submit() ──► sequencer: assign seq ─► journal.append ─► route
 *                                                         ├─ instrument-scoped ─► partition[instrument % N]
 *                                                         ├─ contract-scoped   ─► partition owning the contract
 *                                                         └─ broadcast         ─► every partition (rate fix, EOD accrual)
 *  partition k: SPSC ring ─► LifecycleProcessor (single thread, owns its contracts: no locks)
 * </pre>
 *
 * Contracts are partitioned by instrument, so market data and corporate actions are local to one partition and a
 * contract's events are always applied in sequence order by one thread. Contracts never interact, so the final state is
 * independent of the partition count and of thread interleaving: replaying the journal with any N yields the same
 * {@link #digest()}.
 *
 * <p>Threading contract: {@link #submit(Event)} must be called from one thread at a time (the sequencer is a single
 * writer). Read accessors are valid after {@link #awaitQuiescent()}.
 */
public final class Engine implements AutoCloseable {
    private static final long MAX_TRACKABLE_NS = 60_000_000_000L;
    private static final int BATCH = 256;

    private final EngineConfig config;
    private final EventLog journal;
    private final int n;
    private final LifecycleProcessor[] processors;
    private final SpscRingBuffer[] rings;
    private final SingleWriterRecorder[] recorders;
    private final Histogram[] cumulative;
    private final Thread[] threads;
    private final LongIntHashMap contractInstrument;
    private volatile boolean running;
    private long lastSeq;
    private long submitted;

    public Engine(EngineConfig config, EventLog journal, LifecycleListener listener) {
        this.config = config;
        this.journal = journal;
        this.n = config.partitions();
        this.processors = new LifecycleProcessor[n];
        this.rings = new SpscRingBuffer[n];
        this.recorders = new SingleWriterRecorder[n];
        this.cumulative = new Histogram[n];
        this.threads = new Thread[n];
        this.contractInstrument = new LongIntHashMap(config.expectedContracts(), -1);
        this.lastSeq = journal.lastSequence();
        for (int i = 0; i < n; i++) {
            processors[i] = new LifecycleProcessor(config, listener);
            recorders[i] = new SingleWriterRecorder(MAX_TRACKABLE_NS, 3);
            cumulative[i] = new Histogram(MAX_TRACKABLE_NS, 3);
            if (config.threaded()) {
                rings[i] = new SpscRingBuffer(config.ringCapacity());
            }
        }
    }

    public Engine(EngineConfig config) {
        this(config, EventLog.NONE, LifecycleListener.NO_OP);
    }

    /** Starts partition threads (no-op in inline mode). */
    public Engine start() {
        if (!config.threaded() || running) {
            return this;
        }
        running = true;
        for (int i = 0; i < n; i++) {
            final int p = i;
            threads[i] = new Thread(() -> runPartition(p), "lifecycle-p" + p);
            threads[i].setDaemon(true);
            threads[i].start();
        }
        return this;
    }

    private void runPartition(int p) {
        final SpscRingBuffer ring = rings[p];
        final LifecycleProcessor proc = processors[p];
        final SingleWriterRecorder rec = recorders[p];
        final IdleStrategy idle = IdleStrategy.of(config.idle());
        final SpscRingBuffer.Handler handler = e -> {
            proc.process(e);
            rec.recordValue(Math.min(System.nanoTime() - e.publishNanos, MAX_TRACKABLE_NS));
        };
        while (running) {
            idle.idle(ring.drain(handler, BATCH));
        }
        while (ring.drain(handler, BATCH) > 0) {
            // drain remaining work on shutdown
        }
    }

    /**
     * Sequences, journals and dispatches one input event. Assigns {@code e.seq}. If {@code e.publishNanos} is 0 it
     * is stamped now; benchmarks pre-stamp the intended send time to avoid coordinated omission.
     *
     * @return the assigned sequence number
     */
    public long submit(Event e) {
        e.seq = ++lastSeq;
        if (e.publishNanos == 0) {
            e.publishNanos = System.nanoTime();
        }
        journal.append(e);
        route(e);
        return e.seq;
    }

    /** Re-applies an event read from a journal, keeping its original sequence number (no re-journaling). */
    public void replay(Event recorded) {
        if (recorded.seq != lastSeq + 1) {
            throw new IllegalStateException("replay gap: expected " + (lastSeq + 1) + " got " + recorded.seq);
        }
        lastSeq = recorded.seq;
        recorded.publishNanos = System.nanoTime();
        route(recorded);
    }

    private void route(Event e) {
        submitted++;
        if (EventType.isBroadcast(e.type)) {
            for (int p = 0; p < n; p++) {
                dispatch(p, e);
            }
            return;
        }
        int instrument;
        if (EventType.isContractScoped(e.type)) {
            instrument = contractInstrument.get(e.contractId);
            if (instrument < 0) {
                instrument = 0; // unknown contract: any partition rejects it deterministically
            }
        } else {
            instrument = e.instrumentId;
            if (e.type == EventType.BOOK_TRADE && contractInstrument.get(e.contractId) < 0) {
                contractInstrument.put(e.contractId, e.instrumentId);
            }
        }
        dispatch(partitionOf(instrument), e);
    }

    public int partitionOf(int instrumentId) {
        return Math.floorMod(instrumentId, n);
    }

    private void dispatch(int p, Event e) {
        if (!config.threaded()) {
            processors[p].process(e);
            recorders[p].recordValue(Math.min(System.nanoTime() - e.publishNanos, MAX_TRACKABLE_NS));
            return;
        }
        SpscRingBuffer ring = rings[p];
        long s = ring.claim();
        ring.slot(s).copyFrom(e);
        ring.publish(s);
    }

    /** Blocks until every partition has processed everything submitted so far. */
    public void awaitQuiescent() {
        if (!config.threaded()) {
            return;
        }
        for (SpscRingBuffer ring : rings) {
            int spins = 0;
            while (!ring.isDrained()) {
                if (++spins < 1000) {
                    Thread.onSpinWait();
                } else {
                    Thread.yield();
                }
            }
        }
    }

    // ------------------------------------------------------------------ queries (call after awaitQuiescent)

    public ContractState contract(long contractId) {
        int instrument = contractInstrument.get(contractId);
        if (instrument < 0) {
            return null;
        }
        return processors[partitionOf(instrument)].contract(contractId);
    }

    public List<ContractState> contracts() {
        List<ContractState> out = new ArrayList<>();
        for (LifecycleProcessor p : processors) {
            p.forEach(out::add);
        }
        out.sort(Comparator.comparingLong(c -> c.contractId));
        return out;
    }

    public void forEachContract(Consumer<ContractState> action) {
        for (LifecycleProcessor p : processors) {
            p.forEach(action);
        }
    }

    /** 64-bit digest of all contract state in contract-id order; identical for any partition count. */
    public long digest() {
        return StateDigest.of(contracts());
    }

    public long lastSequence() {
        return lastSeq;
    }

    public long submittedCount() {
        return submitted;
    }

    public long contractUpdates() {
        long t = 0;
        for (LifecycleProcessor p : processors) {
            t += p.contractUpdates();
        }
        return t;
    }

    public long rejected() {
        long t = 0;
        for (LifecycleProcessor p : processors) {
            t += p.rejected();
        }
        return t;
    }

    public long[] processedPerPartition() {
        long[] out = new long[n];
        for (int i = 0; i < n; i++) {
            out[i] = processors[i].processed();
        }
        return out;
    }

    public int partitions() {
        return n;
    }

    public EngineConfig config() {
        return config;
    }

    public long benchmarkRate() {
        return processors[0].benchmarkRate();
    }

    /**
     * Folds latency recorded since the last call into the cumulative histograms and returns the merged total
     * (queue wait + processing, per event per partition). Safe to call while partitions are running.
     */
    public synchronized Histogram latencyHistogram() {
        Histogram merged = new Histogram(MAX_TRACKABLE_NS, 3);
        for (int i = 0; i < n; i++) {
            cumulative[i].add(recorders[i].getIntervalHistogram());
            merged.add(cumulative[i]);
        }
        return merged;
    }

    public LatencyStats latency() {
        return LatencyStats.of(latencyHistogram());
    }

    public synchronized void resetLatency() {
        for (int i = 0; i < n; i++) {
            recorders[i].reset();
            cumulative[i].reset();
        }
    }

    /** Partition threads, e.g. for allocation measurement. Empty in inline mode. */
    public Thread[] partitionThreads() {
        return threads.clone();
    }

    @Override
    public void close() {
        if (running) {
            awaitQuiescent();
            running = false;
            for (Thread t : threads) {
                try {
                    t.join(5_000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        journal.close();
    }
}
