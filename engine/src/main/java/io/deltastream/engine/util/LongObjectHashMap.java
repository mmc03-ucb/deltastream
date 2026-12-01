package io.deltastream.engine.util;

import java.util.Arrays;
import java.util.function.Consumer;

/**
 * Open-addressing (linear probing) hash map from primitive {@code long} keys to objects. Avoids the boxing and
 * per-entry node allocation of {@code HashMap<Long, V>}: lookups and updates of existing keys never allocate.
 * Removal is not supported (closed contracts stay addressable for audit), which keeps probing simple.
 * Not thread-safe: each instance is owned by a single partition thread.
 */
public final class LongObjectHashMap<V> {
    private static final long EMPTY = Long.MIN_VALUE;
    private static final float LOAD_FACTOR = 0.6f;

    private long[] keys;
    private Object[] values;
    private int mask;
    private int size;
    private int resizeAt;

    public LongObjectHashMap(int expected) {
        int cap = Integer.highestOneBit(Math.max(4, (int) (expected / LOAD_FACTOR)) - 1) << 1;
        allocate(cap);
    }

    private void allocate(int cap) {
        keys = new long[cap];
        Arrays.fill(keys, EMPTY);
        values = new Object[cap];
        mask = cap - 1;
        resizeAt = (int) (cap * LOAD_FACTOR);
    }

    private static int mix(long key) {
        long h = key * 0x9E3779B97F4A7C15L; // Fibonacci hashing
        return (int) (h ^ (h >>> 32));
    }

    @SuppressWarnings("unchecked")
    public V get(long key) {
        if (key == EMPTY) {
            throw new IllegalArgumentException("reserved key");
        }
        int i = mix(key) & mask;
        while (true) {
            long k = keys[i];
            if (k == key) {
                return (V) values[i];
            }
            if (k == EMPTY) {
                return null;
            }
            i = (i + 1) & mask;
        }
    }

    public boolean containsKey(long key) {
        return get(key) != null;
    }

    /** Inserts or replaces; returns the previous value or null. */
    @SuppressWarnings("unchecked")
    public V put(long key, V value) {
        if (key == EMPTY) {
            throw new IllegalArgumentException("reserved key");
        }
        if (value == null) {
            throw new IllegalArgumentException("null values not supported");
        }
        int i = mix(key) & mask;
        while (true) {
            long k = keys[i];
            if (k == key) {
                V old = (V) values[i];
                values[i] = value;
                return old;
            }
            if (k == EMPTY) {
                keys[i] = key;
                values[i] = value;
                if (++size > resizeAt) {
                    rehash();
                }
                return null;
            }
            i = (i + 1) & mask;
        }
    }

    private void rehash() {
        long[] oldKeys = keys;
        Object[] oldValues = values;
        allocate(oldKeys.length << 1);
        for (int j = 0; j < oldKeys.length; j++) {
            long k = oldKeys[j];
            if (k != EMPTY) {
                int i = mix(k) & mask;
                while (keys[i] != EMPTY) {
                    i = (i + 1) & mask;
                }
                keys[i] = k;
                values[i] = oldValues[j];
            }
        }
    }

    public int size() {
        return size;
    }

    /** Iterates values in table order (not key order). */
    @SuppressWarnings("unchecked")
    public void forEachValue(Consumer<? super V> action) {
        for (int j = 0; j < keys.length; j++) {
            if (keys[j] != EMPTY) {
                action.accept((V) values[j]);
            }
        }
    }
}
