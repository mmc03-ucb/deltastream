package io.deltastream.server.domain;

import io.deltastream.engine.core.ContractState;
import io.deltastream.engine.core.Engine;
import io.deltastream.engine.core.EngineConfig;
import io.deltastream.engine.core.StateDigest;
import io.deltastream.engine.journal.JournalReader;
import io.deltastream.engine.journal.MappedJournal;
import io.deltastream.engine.metrics.LatencyStats;
import io.deltastream.engine.model.Event;
import io.deltastream.engine.model.EventType;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Owns the live engine, its journal and the read-side projection. All writes go through {@link #submit(Event)}, which
 * is the single sequencer entry point (serialised); reads wait for the partitions to drain first so the API always
 * sees a consistent state that includes every acknowledged command.
 */
@Service
public class EngineService {
    private final Engine engine;
    private final Projection projection = new Projection();
    private final Path journalPath;
    private final int partitions;
    private final NavigableMap<Integer, Long> rateFixes = new TreeMap<>();
    private final Map<Integer, NavigableMap<Integer, Long>> closes = new ConcurrentHashMap<>();
    private long nextContractId = 1;

    public EngineService(@Value("${deltastream.partitions:4}") int partitions,
                         @Value("${deltastream.data-dir:}") String dataDir) {
        this.partitions = partitions;
        try {
            Path dir = dataDir.isBlank() ? Files.createTempDirectory("deltastream") : Path.of(dataDir);
            Files.createDirectories(dir);
            this.journalPath = dir.resolve("core.journal");
            Files.deleteIfExists(journalPath); // the demo book is re-seeded deterministically on every start
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        this.engine = new Engine(EngineConfig.builder().partitions(partitions).idle("backoff").build(),
                MappedJournal.open(journalPath), projection).start();
    }

    /** Sequences one command. Returns the global sequence number. */
    public synchronized long submit(Event e) {
        e.publishNanos = 0;
        long seq = engine.submit(e);
        if (e.type == EventType.RATE_FIX) {
            rateFixes.put(e.date, e.value);
        } else if (e.type == EventType.MARKET_CLOSE) {
            closes.computeIfAbsent(e.instrumentId, k -> new TreeMap<>()).put(e.date, e.price);
        } else if (e.type == EventType.BOOK_TRADE) {
            nextContractId = Math.max(nextContractId, e.contractId + 1);
        }
        return seq;
    }

    public synchronized long allocateContractId() {
        return nextContractId++;
    }

    /** Runs {@code query} against a quiescent engine. */
    public synchronized <T> T read(Function<Engine, T> query) {
        engine.awaitQuiescent();
        return query.apply(engine);
    }

    public ContractState contract(long id) {
        return read(e -> e.contract(id));
    }

    public List<ContractState> contracts() {
        return read(Engine::contracts);
    }

    public Projection projection() {
        read(e -> null); // drain so the projection is complete
        return projection;
    }

    public synchronized NavigableMap<Integer, Long> rateFixes() {
        return new TreeMap<>(rateFixes);
    }

    public synchronized NavigableMap<Integer, Long> closes(int instrumentId) {
        return new TreeMap<>(closes.getOrDefault(instrumentId, new TreeMap<>()));
    }

    public synchronized Long lastClose(int instrumentId) {
        NavigableMap<Integer, Long> m = closes.get(instrumentId);
        return m == null || m.isEmpty() ? null : m.lastEntry().getValue();
    }

    public synchronized int currentDate() {
        return rateFixes.isEmpty() ? (int) java.time.LocalDate.now().toEpochDay() : rateFixes.lastKey();
    }

    /** Events from the journal (the source of truth) matching {@code filter}, oldest first. */
    public List<Event> journalEvents(Predicate<Event> filter, int limit) {
        read(e -> null);
        List<Event> out = new ArrayList<>();
        JournalReader.forEach(journalPath, ev -> {
            if (filter.test(ev)) {
                out.add(ev.copy());
            }
        });
        return out.size() > limit ? out.subList(out.size() - limit, out.size()) : out;
    }

    public record ReplayResult(long events, int partitions, double millis, double eventsPerSec, String liveDigest,
                               String replayDigest, boolean matches) {
    }

    /** Rebuilds state from the journal in a fresh engine and compares digests with the live engine. */
    public ReplayResult replay(int replayPartitions) {
        String live = read(e -> StateDigest.hex(e.digest()));
        try (Engine fresh = new Engine(EngineConfig.builder().partitions(replayPartitions).build()).start()) {
            long t0 = System.nanoTime();
            long n = JournalReader.forEach(journalPath, fresh::replay);
            fresh.awaitQuiescent();
            double ms = (System.nanoTime() - t0) / 1e6;
            String digest = StateDigest.hex(fresh.digest());
            return new ReplayResult(n, replayPartitions, ms, n / (ms / 1000.0), live, digest, live.equals(digest));
        }
    }

    public record EngineStats(int partitions, long lastSequence, long contractUpdates, long rejected,
                              long[] processedPerPartition, LatencyStats latency, String digest, long journalBytes) {
    }

    public EngineStats stats() {
        return read(e -> {
            long bytes;
            try {
                bytes = Files.size(journalPath);
            } catch (IOException ex) {
                bytes = -1;
            }
            return new EngineStats(e.partitions(), e.lastSequence(), e.contractUpdates(), e.rejected(),
                    e.processedPerPartition(), e.latency(), StateDigest.hex(e.digest()), bytes);
        });
    }

    public int partitions() {
        return partitions;
    }

    @PreDestroy
    public void close() {
        engine.close();
    }
}
