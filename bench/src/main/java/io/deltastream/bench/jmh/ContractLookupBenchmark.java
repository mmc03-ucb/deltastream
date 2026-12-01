package io.deltastream.bench.jmh;

import io.deltastream.engine.util.LongObjectHashMap;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

import java.util.HashMap;
import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;

/** Contract lookup by id: open-addressing primitive map vs {@code HashMap<Long, V>} (boxing + node chasing). */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
@State(Scope.Thread)
public class ContractLookupBenchmark {
    private static final int LOOKUPS = 1024;

    @Param({"100000", "1000000"})
    public int contracts;

    private LongObjectHashMap<Object> primitive;
    private HashMap<Long, Object> boxed;
    private long[] probes;

    @Setup
    public void setUp() {
        primitive = new LongObjectHashMap<>(contracts);
        boxed = new HashMap<>(contracts * 2);
        SplittableRandom r = new SplittableRandom(3);
        long[] ids = new long[contracts];
        for (int i = 0; i < contracts; i++) {
            ids[i] = 1_000_000_000L + r.nextLong(1L << 40);
            Object v = new Object();
            primitive.put(ids[i], v);
            boxed.put(ids[i], v);
        }
        probes = new long[LOOKUPS];
        for (int i = 0; i < LOOKUPS; i++) {
            probes[i] = ids[r.nextInt(contracts)];
        }
    }

    @Benchmark
    public void openAddressingLongMap(Blackhole bh) {
        for (long id : probes) {
            bh.consume(primitive.get(id));
        }
    }

    @Benchmark
    public void boxedHashMap(Blackhole bh) {
        for (long id : probes) {
            bh.consume(boxed.get(id));
        }
    }
}
