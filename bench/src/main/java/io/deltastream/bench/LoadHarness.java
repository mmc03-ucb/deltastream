package io.deltastream.bench;

import io.deltastream.engine.core.Engine;
import io.deltastream.engine.core.EngineConfig;
import io.deltastream.engine.core.LifecycleListener;
import io.deltastream.engine.core.StateDigest;
import io.deltastream.engine.journal.EventLog;
import io.deltastream.engine.journal.JournalReader;
import io.deltastream.engine.journal.MappedJournal;
import io.deltastream.engine.metrics.LatencyStats;
import io.deltastream.engine.model.Event;
import io.deltastream.engine.sim.WorkloadGenerator;
import org.HdrHistogram.Histogram;

import java.io.IOException;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * End-to-end load harness. Scenarios:
 *
 * <ul>
 *   <li><b>throughput</b>: full multi-day lifecycle simulation (bookings, unwinds, resets, dividends, closes, EOD
 *   accrual) pushed as fast as the sequencer can go, for 1..N partitions, with and without the journal.</li>
 *   <li><b>latency</b>: open-loop, paced intraday flow at fixed rates. Each event carries its <i>intended</i> send
 *   time, so latency includes any queueing the engine caused (no coordinated omission).</li>
 *   <li><b>replay</b>: rebuild state from the journal written by the throughput run and compare digests.</li>
 *   <li><b>alloc</b>: bytes allocated by partition threads per lifecycle event in steady state.</li>
 * </ul>
 *
 * Usage: {@code java -jar deltastream-bench.jar [--quick] [--scenario all|throughput|latency|replay|alloc]
 * [--out bench-results] [--partitions 1,2,4,8]}
 */
public final class LoadHarness {

    private final boolean quick;
    private final Path out;
    private final int[] partitionCounts;
    static int latencyPartitions = 3;
    private final Map<String, Object> results = new LinkedHashMap<>();
    private final PrintStream log = System.out;

    private LoadHarness(boolean quick, Path out, int[] partitionCounts) {
        this.quick = quick;
        this.out = out;
        this.partitionCounts = partitionCounts;
    }

    public static void main(String[] args) throws Exception {
        boolean quick = false;
        String scenario = "all";
        Path out = Path.of("bench-results");
        int[] parts = {1, 2, 4, 8};
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--quick" -> quick = true;
                case "--scenario" -> scenario = args[++i];
                case "--out" -> out = Path.of(args[++i]);
                case "--latency-partitions" -> latencyPartitions = Integer.parseInt(args[++i]);
                case "--partitions" -> parts = Arrays.stream(args[++i].split(",")).mapToInt(Integer::parseInt).toArray();
                default -> throw new IllegalArgumentException("unknown arg " + args[i]);
            }
        }
        Files.createDirectories(out);
        new LoadHarness(quick, out, parts).run(scenario);
    }

    private WorkloadGenerator.Params lifecycleParams() {
        return quick
                ? WorkloadGenerator.Params.defaults().withSize(200, 10_000, 20)
                : WorkloadGenerator.Params.defaults().withSize(2_000, 100_000, 120);
    }

    private void run(String scenario) throws IOException {
        results.put("generatedAt", Instant.now().toString());
        results.put("environment", environment());
        results.put("quick", quick);
        log.printf("deltastream load harness (%s mode)%n%s%n%n", quick ? "quick" : "full", environment());
        Path journal = Files.createTempFile("deltastream-bench", ".journal");
        try {
            if (scenario.equals("all") || scenario.equals("throughput")) {
                throughput(journal);
            }
            if (scenario.equals("all") || scenario.equals("replay")) {
                replay(journal);
            }
            if (scenario.equals("all") || scenario.equals("latency")) {
                latency();
            }
            if (scenario.equals("all") || scenario.equals("alloc")) {
                allocation();
            }
        } finally {
            Files.deleteIfExists(journal);
        }
        Path json = out.resolve(quick ? "results-quick.json" : "results.json");
        Files.writeString(json, Json.write(results));
        log.println("\nwrote " + json.toAbsolutePath());
    }

    private static Map<String, Object> environment() {
        Map<String, Object> env = new LinkedHashMap<>();
        env.put("java", System.getProperty("java.vm.name") + " " + System.getProperty("java.version"));
        env.put("os", System.getProperty("os.name") + " " + System.getProperty("os.arch"));
        env.put("cpus", Runtime.getRuntime().availableProcessors());
        env.put("maxHeapMb", Runtime.getRuntime().maxMemory() >> 20);
        env.put("gc", ManagementFactory.getGarbageCollectorMXBeans().stream().map(b -> b.getName()).toList());
        return env;
    }

    // ------------------------------------------------------------------------------------------- throughput

    private record RunResult(long events, long updates, long nanos, long digest, LatencyStats latency, long rejected) {
        double eventsPerSec() {
            return events * 1e9 / nanos;
        }

        double updatesPerSec() {
            return updates * 1e9 / nanos;
        }
    }

    private RunResult runLifecycle(EngineConfig cfg, EventLog journal, WorkloadGenerator.Params params) {
        try (Engine engine = new Engine(cfg, journal, LifecycleListener.NO_OP).start()) {
            WorkloadGenerator gen = new WorkloadGenerator(params);
            Event e = new Event();
            long t0 = System.nanoTime();
            while (gen.next(e)) {
                engine.submit(e);
            }
            engine.awaitQuiescent();
            long nanos = System.nanoTime() - t0;
            return new RunResult(engine.submittedCount(), engine.contractUpdates(), nanos, engine.digest(),
                    engine.latency(), engine.rejected());
        }
    }

    private void throughput(Path journalPath) throws IOException {
        WorkloadGenerator.Params params = lifecycleParams();
        int reps = quick ? 1 : 3;
        log.printf("== throughput: %d instruments, %d initial contracts, %d business days%n",
                params.instruments(), params.initialContracts(), params.days());
        // warm-up (JIT) on a smaller run
        runLifecycle(EngineConfig.builder().partitions(2).build(), EventLog.NONE,
                params.withSize(params.instruments(), params.initialContracts() / 4, Math.max(5, params.days() / 4)));

        List<Map<String, Object>> rows = new ArrayList<>();
        Long referenceDigest = null;
        RunResult inline = best(reps, () -> runLifecycle(
                EngineConfig.builder().partitions(1).threaded(false).expectedContracts(200_000).build(),
                EventLog.NONE, params));
        referenceDigest = inline.digest();
        rows.add(row("inline (sequencer thread only)", 0, false, inline, referenceDigest));

        for (int p : partitionCounts) {
            RunResult r = best(reps, () -> runLifecycle(
                    EngineConfig.builder().partitions(p).expectedContracts(200_000).idle("backoff").build(),
                    EventLog.NONE, params));
            rows.add(row(p + " partition" + (p == 1 ? "" : "s"), p, false, r, referenceDigest));
        }
        int jp = partitionCounts[Math.min(2, partitionCounts.length - 1)];
        RunResult journaled = best(reps, () -> {
            try {
                Files.deleteIfExists(journalPath);
            } catch (IOException ex) {
                throw new RuntimeException(ex);
            }
            return runLifecycle(EngineConfig.builder().partitions(jp).expectedContracts(200_000).build(),
                    MappedJournal.open(journalPath), params);
        });
        rows.add(row(jp + " partitions + mmap journal", jp, true, journaled, referenceDigest));
        results.put("throughput", Map.of("params", paramsMap(params), "runs", rows));
        results.put("journalBytes", Files.size(journalPath));
    }

    private interface Run {
        RunResult get();
    }

    /** Best (fastest) of n repetitions, which is the least noisy estimate of capacity on a shared laptop. */
    private RunResult best(int n, Run run) {
        RunResult best = null;
        for (int i = 0; i < n; i++) {
            RunResult r = run.get();
            if (best == null || r.nanos() < best.nanos()) {
                best = r;
            }
        }
        return best;
    }

    private Map<String, Object> row(String name, int partitions, boolean journal, RunResult r, long reference) {
        boolean match = r.digest() == reference;
        log.printf(Locale.ROOT, "  %-34s %,10.0f events/s  %,12.0f contract-updates/s  %7.1f ms  digest=%s %s%n",
                name, r.eventsPerSec(), r.updatesPerSec(), r.nanos() / 1e6, StateDigest.hex(r.digest()),
                match ? "OK" : "MISMATCH");
        if (!match || r.rejected() != 0) {
            throw new IllegalStateException("determinism check failed for " + name);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("partitions", partitions);
        m.put("journal", journal);
        m.put("events", r.events());
        m.put("contractUpdates", r.updates());
        m.put("millis", r.nanos() / 1e6);
        m.put("eventsPerSec", r.eventsPerSec());
        m.put("updatesPerSec", r.updatesPerSec());
        m.put("digest", StateDigest.hex(r.digest()));
        m.put("digestMatchesBaseline", match);
        return m;
    }

    private static Map<String, Object> paramsMap(WorkloadGenerator.Params p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("instruments", p.instruments());
        m.put("initialContracts", p.initialContracts());
        m.put("businessDays", p.days());
        m.put("newTradesPerDay", p.newTradesPerDay());
        m.put("unwindProbability", p.unwindProbability());
        m.put("swapShare", p.swapShare());
        m.put("resetCycleDays", p.resetCycleDays());
        return m;
    }

    // ------------------------------------------------------------------------------------------------ replay

    private void replay(Path journalPath) {
        if (!Files.exists(journalPath)) {
            log.println("== replay skipped (no journal)");
            return;
        }
        log.println("== replay from journal");
        long liveDigest = 0;
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int p : new int[]{1, partitionCounts[partitionCounts.length - 1]}) {
            long best = Long.MAX_VALUE;
            long digest = 0;
            long n = 0;
            for (int rep = 0; rep < (quick ? 1 : 3); rep++) {
                try (Engine engine = new Engine(EngineConfig.builder().partitions(p).expectedContracts(200_000).build())
                        .start()) {
                    long t0 = System.nanoTime();
                    n = JournalReader.forEach(journalPath, engine::replay);
                    engine.awaitQuiescent();
                    best = Math.min(best, System.nanoTime() - t0);
                    digest = engine.digest();
                }
            }
            if (liveDigest == 0) {
                liveDigest = digest;
            }
            double rate = n * 1e9 / best;
            log.printf(Locale.ROOT, "  replay into %d partition(s): %,d events in %.1f ms = %,.0f events/s digest=%s%n",
                    p, n, best / 1e6, rate, StateDigest.hex(digest));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("partitions", p);
            m.put("events", n);
            m.put("millis", best / 1e6);
            m.put("eventsPerSec", rate);
            m.put("digest", StateDigest.hex(digest));
            rows.add(m);
            if (digest != liveDigest) {
                throw new IllegalStateException("replay digest mismatch");
            }
        }
        @SuppressWarnings("unchecked")
        var throughputRuns = (List<Map<String, Object>>) ((Map<String, Object>) results.get("throughput")).get("runs");
        String liveHex = (String) throughputRuns.get(throughputRuns.size() - 1).get("digest");
        boolean ok = liveHex.equals(StateDigest.hex(liveDigest));
        log.println("  replay digest equals live journaled run: " + ok);
        if (!ok) {
            throw new IllegalStateException("replay does not reproduce live state");
        }
        results.put("replay", Map.of("runs", rows, "matchesLive", ok));
    }

    // ----------------------------------------------------------------------------------------------- latency

    private void latency() {
        int partitions = latencyPartitions;
        long[] rates = quick ? new long[]{100_000} : new long[]{100_000, 500_000, 1_000_000, 2_000_000};
        long eventsPerRun = quick ? 300_000 : 1_500_000;
        int reps = quick ? 1 : 3;
        log.printf("== latency: open-loop paced intraday flow, %d partitions, busy-spin, CO-corrected, median of %d%n",
                partitions, reps);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (long rate : rates) {
            List<Map<String, Object>> runs = new ArrayList<>();
            for (int rep = 0; rep < reps; rep++) {
                runs.add(latencyRun(rate, partitions, eventsPerRun));
            }
            // report the run with the median p99.9 (tails are the noisiest statistic on a desktop OS)
            runs.sort(java.util.Comparator.comparingLong(m -> (Long) m.get("p999")));
            Map<String, Object> median = runs.get(runs.size() / 2);
            median.put("p999AcrossRuns", runs.stream().map(m -> m.get("p999")).toList());
            median.put("p99AcrossRuns", runs.stream().map(m -> m.get("p99")).toList());
            log.printf(Locale.ROOT, "  -> target %,d/s median run: p50=%dns p99=%dns p99.9=%dns (p99.9 across runs %s)%n",
                    rate, median.get("p50"), median.get("p99"), median.get("p999"), median.get("p999AcrossRuns"));
            rows.add(median);
        }
        results.put("latency", Map.of("partitions", partitions, "idle", "spin", "repetitions", reps, "runs", rows));
    }

    private Map<String, Object> latencyRun(long rate, int partitions, long eventsPerRun) {
        WorkloadGenerator.Params d = WorkloadGenerator.Params.defaults();
        WorkloadGenerator.Params flow = new WorkloadGenerator.Params(2_000, 50_000, 400_000, 100_000, d.seed(),
                d.newTradesPerDay(), d.unwindProbability(), d.dividendProbability(), d.swapShare(),
                d.resetCycleDays(), false, d.startDate());
        try (Engine engine = new Engine(EngineConfig.builder().partitions(partitions).idle("spin")
                .expectedContracts(200_000).build()).start()) {
            WorkloadGenerator gen = new WorkloadGenerator(flow);
            Event e = new Event();
            // load the initial book and warm up unpaced, then measure
            for (int i = 0; i < 400_000 && gen.next(e); i++) {
                engine.submit(e);
            }
            engine.awaitQuiescent();
            engine.resetLatency();
            long[] gcBefore = gcTotals();
            long interval = 1_000_000_000L / rate;
            long start = System.nanoTime() + 1_000_000;
            long sent = 0;
            while (sent < eventsPerRun && gen.next(e)) {
                long intended = start + sent * interval;
                while (System.nanoTime() < intended) {
                    Thread.onSpinWait();
                }
                e.publishNanos = intended;
                engine.submit(e);
                sent++;
            }
            engine.awaitQuiescent();
            long elapsed = System.nanoTime() - start;
            long[] gcAfter = gcTotals();
            Histogram h = engine.latencyHistogram();
            LatencyStats s = LatencyStats.of(h);
            double achieved = sent * 1e9 / elapsed;
            log.printf(Locale.ROOT, "  target %,9d/s achieved %,10.0f/s  %s  gc=%d (%d ms)%n", rate, achieved, s,
                    gcAfter[0] - gcBefore[0], gcAfter[1] - gcBefore[1]);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("targetRate", rate);
            m.put("achievedRate", achieved);
            m.put("events", sent);
            m.put("p50", s.p50());
            m.put("p90", s.p90());
            m.put("p99", s.p99());
            m.put("p999", s.p999());
            m.put("p9999", s.p9999());
            m.put("max", s.max());
            m.put("mean", s.mean());
            m.put("percentiles", percentileCurve(h));
            m.put("gcCollections", gcAfter[0] - gcBefore[0]);
            m.put("gcMillis", gcAfter[1] - gcBefore[1]);
            return m;
        }
    }

    private static long[] gcTotals() {
        long count = 0;
        long millis = 0;
        for (var gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            count += Math.max(0, gc.getCollectionCount());
            millis += Math.max(0, gc.getCollectionTime());
        }
        return new long[]{count, millis};
    }

    private static List<List<Number>> percentileCurve(Histogram h) {
        List<List<Number>> pts = new ArrayList<>();
        double[] ps = {0, 25, 50, 75, 90, 95, 99, 99.5, 99.9, 99.95, 99.99, 99.999, 100};
        for (double p : ps) {
            pts.add(List.of(p, h.getValueAtPercentile(p)));
        }
        return pts;
    }

    // -------------------------------------------------------------------------------------------- allocation

    private void allocation() {
        log.println("== allocation: steady-state lifecycle events (after the initial book is loaded)");
        var mx = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        int partitions = 4;
        WorkloadGenerator.Params base = lifecycleParams();
        WorkloadGenerator.Params p = new WorkloadGenerator.Params(base.instruments(), base.initialContracts(),
                base.initialContracts() + 1, base.days(), base.seed(), 0, base.unwindProbability(),
                base.dividendProbability(), base.swapShare(), base.resetCycleDays(), true, base.startDate());
        try (Engine engine = new Engine(EngineConfig.builder().partitions(partitions).idle("backoff")
                .expectedContracts(200_000).build()).start()) {
            WorkloadGenerator gen = new WorkloadGenerator(p);
            Event e = new Event();
            for (int i = 0; i < p.initialContracts() && gen.next(e); i++) {
                engine.submit(e);
            }
            // one simulated day to let maps/histograms settle
            int firstDayEnd = 0;
            while (gen.next(e)) {
                engine.submit(e);
                if (e.type == io.deltastream.engine.model.EventType.ACCRUE && ++firstDayEnd == 1) {
                    break;
                }
            }
            engine.awaitQuiescent();
            engine.latencyHistogram();
            Thread[] threads = engine.partitionThreads();
            long before = 0;
            for (Thread t : threads) {
                before += mx.getThreadAllocatedBytes(t.threadId());
            }
            long seqBefore = mx.getThreadAllocatedBytes(Thread.currentThread().threadId());
            long updatesBefore = engine.contractUpdates();
            long eventsBefore = engine.submittedCount();
            while (gen.next(e)) {
                engine.submit(e);
            }
            engine.awaitQuiescent();
            long seqAfter = mx.getThreadAllocatedBytes(Thread.currentThread().threadId());
            long after = 0;
            for (Thread t : threads) {
                after += mx.getThreadAllocatedBytes(t.threadId());
            }
            long events = engine.submittedCount() - eventsBefore;
            long updates = engine.contractUpdates() - updatesBefore;
            long bytes = after - before;
            log.printf(Locale.ROOT, "  partition threads allocated %,d bytes over %,d events / %,d contract updates "
                    + "(%.4f bytes/event); sequencer thread %,d bytes%n", bytes, events, updates,
                    (double) bytes / events, seqAfter - seqBefore);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("events", events);
            m.put("contractUpdates", updates);
            m.put("partitionThreadBytes", bytes);
            m.put("bytesPerEvent", (double) bytes / events);
            m.put("sequencerThreadBytes", seqAfter - seqBefore);
            results.put("allocation", m);
        }
    }
}
