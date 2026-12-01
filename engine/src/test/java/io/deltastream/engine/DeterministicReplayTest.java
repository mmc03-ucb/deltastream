package io.deltastream.engine;

import io.deltastream.engine.core.Engine;
import io.deltastream.engine.core.EngineConfig;
import io.deltastream.engine.core.LifecycleListener;
import io.deltastream.engine.core.StateDigest;
import io.deltastream.engine.journal.EventLog;
import io.deltastream.engine.journal.JournalReader;
import io.deltastream.engine.journal.MappedJournal;
import io.deltastream.engine.model.Event;
import io.deltastream.engine.sim.WorkloadGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The core event-sourcing guarantee: state is a pure function of the sequenced input stream, independent of
 * partition count, threading and wall-clock timing.
 */
class DeterministicReplayTest {

    private static final WorkloadGenerator.Params PARAMS =
            WorkloadGenerator.Params.defaults().withSize(200, 5_000, 30);

    @TempDir
    Path dir;

    private static long run(EngineConfig cfg, EventLog log) {
        try (Engine engine = new Engine(cfg, log, LifecycleListener.NO_OP).start()) {
            WorkloadGenerator gen = new WorkloadGenerator(PARAMS);
            Event e = new Event();
            while (gen.next(e)) {
                engine.submit(e);
            }
            engine.awaitQuiescent();
            assertThat(engine.rejected()).isZero();
            return engine.digest();
        }
    }

    private static long baseline() {
        return run(EngineConfig.builder().partitions(1).threaded(false).build(), EventLog.NONE);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4, 8})
    void threadedEngineMatchesSingleThreadedBaselineForAnyPartitionCount(int partitions) {
        long threaded = run(EngineConfig.builder().partitions(partitions).threaded(true).ringCapacity(256)
                .idle("backoff").build(), EventLog.NONE);
        assertThat(StateDigest.hex(threaded)).isEqualTo(StateDigest.hex(baseline()));
    }

    @Test
    void replayingTheJournalReproducesStateExactly() {
        Path journal = dir.resolve("core.journal");
        long live = run(EngineConfig.builder().partitions(4).threaded(true).build(), MappedJournal.open(journal));

        for (int partitions : new int[]{1, 6}) {
            try (Engine replay = new Engine(EngineConfig.builder().partitions(partitions).threaded(true).build())
                    .start()) {
                long n = JournalReader.forEach(journal, replay::replay);
                replay.awaitQuiescent();
                assertThat(n).isGreaterThan(20_000);
                assertThat(replay.digest()).isEqualTo(live);
            }
        }
    }

    @Test
    void differentInputsProduceDifferentDigests() {
        long a = baseline();
        long b;
        try (Engine engine = new Engine(EngineConfig.builder().partitions(1).threaded(false).build())) {
            WorkloadGenerator gen = new WorkloadGenerator(PARAMS.withSeed(43));
            Event e = new Event();
            while (gen.next(e)) {
                engine.submit(e);
            }
            b = engine.digest();
        }
        assertThat(a).isNotEqualTo(b);
    }
}
