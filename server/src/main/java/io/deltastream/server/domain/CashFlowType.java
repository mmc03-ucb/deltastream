package io.deltastream.server.domain;

public enum CashFlowType {
    BOOKED(false),
    /** Swap financing accrued for one period (settled at the next reset/unwind). */
    FINANCING_ACCRUAL(false),
    /** CFD financing charged daily. */
    FINANCING_CHARGE(false),
    RESET_PERFORMANCE(true),
    RESET_FINANCING(true),
    DIVIDEND(true),
    UNWIND_PERFORMANCE(true),
    UNWIND_FINANCING(true);

    /** Whether this is a settlement amount that appears on a counterparty statement (and is reconciled). */
    public final boolean settled;

    CashFlowType(boolean settled) {
        this.settled = settled;
    }
}
