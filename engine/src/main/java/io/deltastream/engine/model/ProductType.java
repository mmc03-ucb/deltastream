package io.deltastream.engine.model;

/** Synthetic Delta One products supported by the engine. */
public final class ProductType {
    /**
     * Equity total return swap: financing accrues and is settled with performance at each periodic reset.
     */
    public static final byte EQUITY_SWAP = 1;
    /** Contract for difference: no resets; financing is charged daily; P&amp;L is realised on unwind. */
    public static final byte CFD = 2;

    private ProductType() {
    }

    public static String name(byte p) {
        return switch (p) {
            case EQUITY_SWAP -> "EQUITY_SWAP";
            case CFD -> "CFD";
            default -> "UNKNOWN(" + p + ")";
        };
    }

    public static byte parse(String s) {
        return switch (s.trim().toUpperCase()) {
            case "EQUITY_SWAP", "SWAP", "TRS" -> EQUITY_SWAP;
            case "CFD" -> CFD;
            default -> throw new IllegalArgumentException("unknown product: " + s);
        };
    }
}
