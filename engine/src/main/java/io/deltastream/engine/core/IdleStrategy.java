package io.deltastream.engine.core;

import java.util.concurrent.locks.LockSupport;

/** What a partition thread does when its ring is empty. */
public interface IdleStrategy {
    /** @param workCount events processed in the last poll; 0 means idle */
    void idle(int workCount);

    static IdleStrategy of(String name) {
        return switch (name) {
            case "spin" -> new BusySpin();
            case "backoff" -> new Backoff();
            default -> throw new IllegalArgumentException("unknown idle strategy: " + name);
        };
    }

    /** Lowest latency; burns a core per partition. */
    final class BusySpin implements IdleStrategy {
        @Override
        public void idle(int workCount) {
            if (workCount == 0) {
                Thread.onSpinWait();
            }
        }
    }

    /** Spin, then yield, then park with exponential backoff up to 1 ms. Friendly to shared hosts and CI. */
    final class Backoff implements IdleStrategy {
        private static final int SPINS = 200;
        private static final int YIELDS = 50;
        private static final long MIN_PARK_NS = 1_000;
        private static final long MAX_PARK_NS = 1_000_000;
        private int idleCount;
        private long parkNs = MIN_PARK_NS;

        @Override
        public void idle(int workCount) {
            if (workCount > 0) {
                idleCount = 0;
                parkNs = MIN_PARK_NS;
                return;
            }
            idleCount++;
            if (idleCount < SPINS) {
                Thread.onSpinWait();
            } else if (idleCount < SPINS + YIELDS) {
                Thread.yield();
            } else {
                LockSupport.parkNanos(parkNs);
                parkNs = Math.min(parkNs << 1, MAX_PARK_NS);
            }
        }
    }
}
