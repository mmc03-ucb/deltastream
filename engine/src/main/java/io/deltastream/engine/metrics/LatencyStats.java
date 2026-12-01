package io.deltastream.engine.metrics;

import org.HdrHistogram.Histogram;

/** Immutable summary of a latency histogram, in nanoseconds. */
public record LatencyStats(long count, double mean, long p50, long p90, long p99, long p999, long p9999, long max) {

    public static LatencyStats of(Histogram h) {
        if (h.getTotalCount() == 0) {
            return new LatencyStats(0, 0, 0, 0, 0, 0, 0, 0);
        }
        return new LatencyStats(h.getTotalCount(), h.getMean(), h.getValueAtPercentile(50),
                h.getValueAtPercentile(90), h.getValueAtPercentile(99), h.getValueAtPercentile(99.9),
                h.getValueAtPercentile(99.99), h.getMaxValue());
    }

    @Override
    public String toString() {
        return String.format("n=%d mean=%.0fns p50=%dns p90=%dns p99=%dns p99.9=%dns p99.99=%dns max=%dns",
                count, mean, p50, p90, p99, p999, p9999, max);
    }
}
