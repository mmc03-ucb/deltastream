package io.deltastream.engine.model;

/**
 * Input event types on the sequenced core stream. Values are stable: they are persisted in the journal.
 */
public final class EventType {
    /** New trade: contractId, accountId, instrumentId, product, qty (signed), price, value = financing spread. */
    public static final byte BOOK_TRADE = 1;
    /** End-of-day close: instrumentId, price. Marks open contracts to market. */
    public static final byte MARKET_CLOSE = 2;
    /** Benchmark rate fixing (overnight rate): value = annual rate. Broadcast to every partition. */
    public static final byte RATE_FIX = 3;
    /** End-of-day financing accrual tick: days = calendar days accrued. Broadcast to every partition. */
    public static final byte ACCRUE = 4;
    /** Swap reset: contractId, price. Settles performance and accrued financing, re-strikes the notional. */
    public static final byte RESET = 5;
    /** Dividend ex-date: instrumentId, value = gross dividend per share (price scale). */
    public static final byte DIVIDEND = 6;
    /** Partial or full unwind: contractId, qty (positive quantity to close), price. */
    public static final byte UNWIND = 7;

    private EventType() {
    }

    public static String name(byte type) {
        return switch (type) {
            case BOOK_TRADE -> "BOOK_TRADE";
            case MARKET_CLOSE -> "MARKET_CLOSE";
            case RATE_FIX -> "RATE_FIX";
            case ACCRUE -> "ACCRUE";
            case RESET -> "RESET";
            case DIVIDEND -> "DIVIDEND";
            case UNWIND -> "UNWIND";
            default -> "UNKNOWN(" + type + ")";
        };
    }

    public static boolean isBroadcast(byte type) {
        return type == RATE_FIX || type == ACCRUE;
    }

    public static boolean isContractScoped(byte type) {
        return type == RESET || type == UNWIND;
    }
}
