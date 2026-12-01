package io.deltastream.server.recon;

/** Root-cause taxonomy for swap/CFD cash-flow breaks against a counterparty statement. */
public enum RootCause {
    DIVIDEND_PASS_THROUGH("Counterparty applied a different dividend pass-through (withholding) rate"),
    MISSING_CASHFLOW("A cash flow is present on one side only (missed corporate action or booking)"),
    FINANCING_SPREAD("Financing was computed with a different spread over the benchmark"),
    DAY_COUNT_CONVENTION("Financing was computed with a different day-count basis (e.g. ACT/365 vs ACT/360)"),
    RESET_PRICE("Performance was computed from a different reset price (e.g. a stale close)"),
    UNWIND_QUANTITY("Unwind performance was computed on a different quantity"),
    UNKNOWN("Root cause could not be determined");

    public final String description;

    RootCause(String description) {
        this.description = description;
    }
}
