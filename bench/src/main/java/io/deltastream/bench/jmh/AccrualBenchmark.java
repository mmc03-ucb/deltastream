package io.deltastream.bench.jmh;

import io.deltastream.engine.util.Fixed;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;

/** Daily financing accrual: scaled-long fixed point vs the textbook BigDecimal implementation. */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
@State(Scope.Thread)
public class AccrualBenchmark {
    private static final int N = 1024;
    private static final BigDecimal BASIS = BigDecimal.valueOf(360);
    private long[] notionals;
    private long[] rates;
    private BigDecimal[] bdNotionals;
    private BigDecimal[] bdRates;

    @Setup
    public void setUp() {
        SplittableRandom r = new SplittableRandom(1);
        notionals = new long[N];
        rates = new long[N];
        bdNotionals = new BigDecimal[N];
        bdRates = new BigDecimal[N];
        for (int i = 0; i < N; i++) {
            notionals[i] = Fixed.money(r.nextDouble(-5e6, 5e6));
            rates[i] = Fixed.ratePct(r.nextDouble(3, 7));
            bdNotionals[i] = Fixed.toDecimal(notionals[i], Fixed.MONEY_SCALE);
            bdRates[i] = Fixed.toDecimal(rates[i], Fixed.RATE_SCALE);
        }
    }

    @Benchmark
    public void fixedPoint(Blackhole bh) {
        for (int i = 0; i < N; i++) {
            bh.consume(Fixed.financing(notionals[i], rates[i], 1));
        }
    }

    @Benchmark
    public void bigDecimal(Blackhole bh) {
        for (int i = 0; i < N; i++) {
            bh.consume(bdNotionals[i].multiply(bdRates[i]).divide(BASIS, MathContext.DECIMAL64)
                    .setScale(6, RoundingMode.HALF_UP).negate());
        }
    }
}
