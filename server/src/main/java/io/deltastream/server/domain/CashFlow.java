package io.deltastream.server.domain;

/**
 * One derived lifecycle effect for a contract (the "output" stream). Amounts are fixed-point micro-units, from the
 * client's point of view.
 *
 * @param strike the contract strike before this event (resets and unwinds), for audit and investigation
 */
public record CashFlow(long seq, int date, long contractId, CashFlowType type, long amount, long rate, long qty,
                       long price, long strike, long notional, int days) {
}
