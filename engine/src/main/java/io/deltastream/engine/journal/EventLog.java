package io.deltastream.engine.journal;

import io.deltastream.engine.model.Event;

/** Append-only log of sequenced input events: the source of truth that replay rebuilds state from. */
public interface EventLog extends AutoCloseable {
    /** Discards events (benchmarks that isolate processing cost). */
    EventLog NONE = new EventLog() {
        @Override
        public void append(Event e) {
        }

        @Override
        public long lastSequence() {
            return 0;
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };

    void append(Event e);

    /** Highest sequence number appended (0 if empty). */
    long lastSequence();

    /** Forces appended records to durable storage. */
    void flush();

    @Override
    void close();
}
