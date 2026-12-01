package io.deltastream.engine.core;

import io.deltastream.engine.model.Event;

/**
 * Bounded single-producer / single-consumer ring of pre-allocated {@link Event} slots (Disruptor-style). The
 * producer claims a slot, fills it in place and publishes; the consumer drains every available slot in one batch and
 * releases them with a single store. No locks, no allocation, no per-event volatile writes on the consumer side.
 */
public final class SpscRingBuffer {
    private final Event[] slots;
    private final int mask;
    private final int capacity;
    /** Highest published sequence (written by producer). */
    private final Sequence published = new Sequence(-1);
    /** Highest consumed sequence (written by consumer). */
    private final Sequence consumed = new Sequence(-1);

    // producer-local state
    private long nextToClaim = 0;
    private long cachedConsumed = -1;

    /** Consumer-side handler. */
    @FunctionalInterface
    public interface Handler {
        void onEvent(Event e);
    }

    public SpscRingBuffer(int capacity) {
        if (Integer.bitCount(capacity) != 1) {
            throw new IllegalArgumentException("capacity must be a power of two");
        }
        this.capacity = capacity;
        this.mask = capacity - 1;
        this.slots = new Event[capacity];
        for (int i = 0; i < capacity; i++) {
            slots[i] = new Event();
        }
    }

    /** Producer: claims the next slot, waiting (spin/yield) while the ring is full. Returns its sequence. */
    public long claim() {
        long seq = nextToClaim;
        long wrapPoint = seq - capacity;
        if (cachedConsumed < wrapPoint) {
            int spins = 0;
            while ((cachedConsumed = consumed.getAcquire()) < wrapPoint) {
                if (++spins < 100) {
                    Thread.onSpinWait();
                } else {
                    Thread.yield();
                }
            }
        }
        nextToClaim = seq + 1;
        return seq;
    }

    public Event slot(long seq) {
        return slots[(int) seq & mask];
    }

    /** Producer: makes the claimed slot visible to the consumer. */
    public void publish(long seq) {
        published.setRelease(seq);
    }

    /**
     * Consumer: processes every published, unconsumed slot (up to {@code limit}) and releases them.
     *
     * @return number of events processed
     */
    public int drain(Handler handler, int limit) {
        long from = consumed.getPlain() + 1;
        long available = published.getAcquire();
        if (available < from) {
            return 0;
        }
        long to = Math.min(available, from + limit - 1);
        for (long s = from; s <= to; s++) {
            handler.onEvent(slots[(int) s & mask]);
        }
        consumed.setRelease(to);
        return (int) (to - from + 1);
    }

    /** True once the consumer has processed everything the producer published. */
    public boolean isDrained() {
        return consumed.getAcquire() >= published.getAcquire();
    }

    public long publishedSequence() {
        return published.getAcquire();
    }

    public long consumedSequence() {
        return consumed.getAcquire();
    }

    public int capacity() {
        return capacity;
    }
}
