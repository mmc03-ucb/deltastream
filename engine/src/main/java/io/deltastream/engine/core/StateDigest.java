package io.deltastream.engine.core;

import java.util.List;

/** Order-sensitive 64-bit digest over contract state (FNV-1a over 64-bit words with a final avalanche). */
public final class StateDigest {
    private static final long FNV_OFFSET = 0xcbf29ce484222325L;
    private static final long FNV_PRIME = 0x100000001b3L;

    private StateDigest() {
    }

    public static long of(List<ContractState> sortedById) {
        long h = FNV_OFFSET;
        for (ContractState c : sortedById) {
            h = mix(h, c.contractId);
            h = mix(h, c.accountId);
            h = mix(h, c.instrumentId);
            h = mix(h, c.product);
            h = mix(h, c.qty);
            h = mix(h, c.resetPrice);
            h = mix(h, c.lastPrice);
            h = mix(h, c.accruedFinancing);
            h = mix(h, c.settledFinancing);
            h = mix(h, c.realizedPnl);
            h = mix(h, c.dividends);
            h = mix(h, c.lastResetDate);
            h = mix(h, c.resets);
            h = mix(h, c.status);
            h = mix(h, c.lastSeq);
        }
        return avalanche(h);
    }

    private static long mix(long h, long v) {
        return (h ^ v) * FNV_PRIME;
    }

    private static long avalanche(long z) {
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }

    public static String hex(long digest) {
        return String.format("%016x", digest);
    }
}
