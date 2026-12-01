package io.deltastream.engine.journal;

import io.deltastream.engine.model.Event;

import java.nio.ByteBuffer;

/**
 * Fixed 64-byte little-endian record layout for one sequenced event. Fixed-size records make the journal seekable by
 * sequence number ({@code offset = header + (seq-1) * 64}) and encoding/decoding allocation-free.
 *
 * <pre>
 *  0 seq          long     |  32 qty     long
 *  8 type         byte     |  40 price   long
 *  9 product      byte     |  48 value   long
 * 10 reserved     short    |  56 date    int
 * 12 instrument   int      |  60 days    int
 * 16 contractId   long
 * 24 accountId    long
 * </pre>
 *
 * The sequence number is written last so a torn write (crash mid-record) leaves seq = 0 and is ignored on recovery.
 */
public final class JournalCodec {
    public static final int RECORD_SIZE = 64;

    private JournalCodec() {
    }

    public static void encode(ByteBuffer buf, int offset, Event e) {
        buf.put(offset + 8, e.type);
        buf.put(offset + 9, e.product);
        buf.putShort(offset + 10, (short) 0);
        buf.putInt(offset + 12, e.instrumentId);
        buf.putLong(offset + 16, e.contractId);
        buf.putLong(offset + 24, e.accountId);
        buf.putLong(offset + 32, e.qty);
        buf.putLong(offset + 40, e.price);
        buf.putLong(offset + 48, e.value);
        buf.putInt(offset + 56, e.date);
        buf.putInt(offset + 60, e.days);
        buf.putLong(offset, e.seq); // last: commit marker
    }

    /** Decodes into {@code e}; returns the sequence number (0 = empty / torn record). */
    public static long decode(ByteBuffer buf, int offset, Event e) {
        e.seq = buf.getLong(offset);
        e.type = buf.get(offset + 8);
        e.product = buf.get(offset + 9);
        e.instrumentId = buf.getInt(offset + 12);
        e.contractId = buf.getLong(offset + 16);
        e.accountId = buf.getLong(offset + 24);
        e.qty = buf.getLong(offset + 32);
        e.price = buf.getLong(offset + 40);
        e.value = buf.getLong(offset + 48);
        e.date = buf.getInt(offset + 56);
        e.days = buf.getInt(offset + 60);
        e.publishNanos = 0;
        return e.seq;
    }
}
