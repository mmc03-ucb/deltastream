package io.deltastream.engine.core;

import io.deltastream.engine.util.Fixed;

/**
 * Engine configuration. Immutable; build with {@link #builder()}.
 *
 * @param partitions                number of lifecycle partitions (one thread each in threaded mode)
 * @param threaded                  run partitions on their own threads behind SPSC ring buffers; when false every
 *                                  event is processed inline on the sequencer thread (deterministic baseline)
 * @param ringCapacity              slots per partition ring (power of two)
 * @param idle                      idle strategy for partition threads: "spin" or "backoff"
 * @param swapDividendPassThrough   share of the gross dividend paid to a long swap holder (rate scale)
 * @param cfdDividendPassThrough    share of the gross dividend paid to a long CFD holder (rate scale)
 * @param expectedContracts         sizing hint for the primitive maps
 */
public record EngineConfig(int partitions, boolean threaded, int ringCapacity, String idle,
                           long swapDividendPassThrough, long cfdDividendPassThrough, int expectedContracts) {

    public EngineConfig {
        if (partitions < 1) {
            throw new IllegalArgumentException("partitions must be >= 1");
        }
        if (Integer.bitCount(ringCapacity) != 1) {
            throw new IllegalArgumentException("ringCapacity must be a power of two");
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private int partitions = 4;
        private boolean threaded = true;
        private int ringCapacity = 1 << 14;
        private String idle = "backoff";
        private long swapDividendPassThrough = Fixed.ratePct(85);
        private long cfdDividendPassThrough = Fixed.ratePct(100);
        private int expectedContracts = 1024;

        public Builder partitions(int p) {
            this.partitions = p;
            return this;
        }

        public Builder threaded(boolean t) {
            this.threaded = t;
            return this;
        }

        public Builder ringCapacity(int c) {
            this.ringCapacity = c;
            return this;
        }

        public Builder idle(String i) {
            this.idle = i;
            return this;
        }

        public Builder swapDividendPassThrough(long r) {
            this.swapDividendPassThrough = r;
            return this;
        }

        public Builder cfdDividendPassThrough(long r) {
            this.cfdDividendPassThrough = r;
            return this;
        }

        public Builder expectedContracts(int n) {
            this.expectedContracts = n;
            return this;
        }

        public EngineConfig build() {
            return new EngineConfig(partitions, threaded, ringCapacity, idle, swapDividendPassThrough,
                    cfdDividendPassThrough, expectedContracts);
        }
    }
}
