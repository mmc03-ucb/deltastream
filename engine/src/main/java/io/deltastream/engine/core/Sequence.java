package io.deltastream.engine.core;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

abstract class SequenceLhsPadding {
    @SuppressWarnings("unused")
    protected long p1, p2, p3, p4, p5, p6, p7;
}

abstract class SequenceValue extends SequenceLhsPadding {
    protected volatile long value;
}

abstract class SequenceRhsPadding extends SequenceValue {
    @SuppressWarnings("unused")
    protected long p9, p10, p11, p12, p13, p14, p15;
}

/**
 * A cache-line padded sequence counter (avoids false sharing between producer and consumer cursors). Uses
 * release/acquire access instead of full volatile fences on the hot path.
 */
public final class Sequence extends SequenceRhsPadding {
    private static final VarHandle VALUE;

    static {
        try {
            VALUE = MethodHandles.lookup().findVarHandle(SequenceValue.class, "value", long.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    public Sequence(long initial) {
        VALUE.setRelease(this, initial);
    }

    public long getAcquire() {
        return (long) VALUE.getAcquire(this);
    }

    public void setRelease(long v) {
        VALUE.setRelease(this, v);
    }

    public long getPlain() {
        return (long) VALUE.get(this);
    }
}
