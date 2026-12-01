package io.deltastream.engine.model;

/**
 * Mutable flyweight for one sequenced input event. Instances are pre-allocated in ring-buffer slots and
 * re-used, so the hot path never allocates. Field meaning depends on {@link #type}; see {@link EventType}.
 *
 * <p>Encoded in the journal as a fixed 64-byte record (see {@code JournalCodec}).
 */
public final class Event {
    /** Global sequence number assigned by the sequencer; total order of the core stream. */
    public long seq;
    public byte type;
    public byte product;
    public int instrumentId;
    public long contractId;
    public long accountId;
    public long qty;
    public long price;
    /** Spread for BOOK_TRADE, rate for RATE_FIX, gross dividend per share for DIVIDEND. */
    public long value;
    /** Business date as epoch day. */
    public int date;
    /** Accrual days for ACCRUE. */
    public int days;

    /** Not persisted: System.nanoTime() at publish, for latency measurement only. */
    public long publishNanos;

    public Event clear() {
        seq = 0;
        type = 0;
        product = 0;
        instrumentId = 0;
        contractId = 0;
        accountId = 0;
        qty = 0;
        price = 0;
        value = 0;
        date = 0;
        days = 0;
        publishNanos = 0;
        return this;
    }

    /** Copies all persisted fields (and the latency stamp) from {@code o}. */
    public void copyFrom(Event o) {
        seq = o.seq;
        type = o.type;
        product = o.product;
        instrumentId = o.instrumentId;
        contractId = o.contractId;
        accountId = o.accountId;
        qty = o.qty;
        price = o.price;
        value = o.value;
        date = o.date;
        days = o.days;
        publishNanos = o.publishNanos;
    }

    public Event copy() {
        Event e = new Event();
        e.copyFrom(this);
        return e;
    }

    // ---- fluent factories (allocate; for tests, tools and the API layer, not the hot path) ----

    public static Event bookTrade(long contractId, long accountId, int instrumentId, byte product, long qty,
                                  long price, long spread, int date) {
        Event e = new Event();
        e.type = EventType.BOOK_TRADE;
        e.contractId = contractId;
        e.accountId = accountId;
        e.instrumentId = instrumentId;
        e.product = product;
        e.qty = qty;
        e.price = price;
        e.value = spread;
        e.date = date;
        return e;
    }

    public static Event marketClose(int instrumentId, long price, int date) {
        Event e = new Event();
        e.type = EventType.MARKET_CLOSE;
        e.instrumentId = instrumentId;
        e.price = price;
        e.date = date;
        return e;
    }

    public static Event rateFix(long rate, int date) {
        Event e = new Event();
        e.type = EventType.RATE_FIX;
        e.value = rate;
        e.date = date;
        return e;
    }

    public static Event accrue(int date, int days) {
        Event e = new Event();
        e.type = EventType.ACCRUE;
        e.date = date;
        e.days = days;
        return e;
    }

    public static Event reset(long contractId, long price, int date) {
        Event e = new Event();
        e.type = EventType.RESET;
        e.contractId = contractId;
        e.price = price;
        e.date = date;
        return e;
    }

    public static Event dividend(int instrumentId, long perShare, int date) {
        Event e = new Event();
        e.type = EventType.DIVIDEND;
        e.instrumentId = instrumentId;
        e.value = perShare;
        e.date = date;
        return e;
    }

    public static Event unwind(long contractId, long qty, long price, int date) {
        Event e = new Event();
        e.type = EventType.UNWIND;
        e.contractId = contractId;
        e.qty = qty;
        e.price = price;
        e.date = date;
        return e;
    }

    @Override
    public String toString() {
        return "Event{seq=" + seq + ", type=" + EventType.name(type) + ", product=" + product
                + ", instrument=" + instrumentId + ", contract=" + contractId + ", account=" + accountId
                + ", qty=" + qty + ", price=" + price + ", value=" + value + ", date=" + date
                + ", days=" + days + '}';
    }
}
