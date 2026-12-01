package io.deltastream.engine.core;

import io.deltastream.engine.model.ProductType;

/**
 * Mutable state of one swap / CFD contract, owned by exactly one partition thread. All amounts are fixed-point
 * longs (see {@link io.deltastream.engine.util.Fixed}); cash amounts are from the client's point of view
 * (positive = paid to the client).
 */
public final class ContractState {
    public static final byte OPEN = 1;
    public static final byte CLOSED = 2;

    public final long contractId;
    public final long accountId;
    public final int instrumentId;
    public final byte product;
    public final long spread;
    public final long entryPrice;
    public final int tradeDate;

    /** Signed open quantity (positive = client long). */
    public long qty;
    /** Strike for performance: entry price, then the last reset price. */
    public long resetPrice;
    /** Last mark (market close) price. */
    public long lastPrice;
    /** Financing accrued since the last reset and not yet settled. */
    public long accruedFinancing;
    /** Financing settled (at resets, unwinds or, for CFDs, daily). */
    public long settledFinancing;
    /** Performance settled at resets and unwinds. */
    public long realizedPnl;
    /** Dividend amounts (manufactured dividends) paid to (+) or by (-) the client. */
    public long dividends;
    public int lastResetDate;
    public int lastEventDate;
    public int resets;
    public byte status = OPEN;
    /** Sequence number of the last event that changed this contract. */
    public long lastSeq;

    /** Intrusive link for the per-instrument contract list inside a partition. */
    ContractState nextOnInstrument;

    public ContractState(long contractId, long accountId, int instrumentId, byte product, long qty, long price,
                         long spread, int tradeDate) {
        this.contractId = contractId;
        this.accountId = accountId;
        this.instrumentId = instrumentId;
        this.product = product;
        this.spread = spread;
        this.entryPrice = price;
        this.tradeDate = tradeDate;
        this.qty = qty;
        this.resetPrice = price;
        this.lastPrice = price;
        this.lastResetDate = tradeDate;
        this.lastEventDate = tradeDate;
    }

    /** Signed money notional at the current strike. Prices and money share a scale, so no rescaling. */
    public long notional() {
        return Math.multiplyExact(qty, resetPrice);
    }

    /** Unrealised performance against the current strike at the last mark. */
    public long unrealizedPnl() {
        return Math.multiplyExact(qty, lastPrice - resetPrice);
    }

    /** Total economic P&amp;L to the client: realised + unrealised + dividends + all financing. */
    public long totalPnl() {
        return realizedPnl + unrealizedPnl() + dividends + settledFinancing + accruedFinancing;
    }

    public boolean isOpen() {
        return status == OPEN;
    }

    public boolean isSwap() {
        return product == ProductType.EQUITY_SWAP;
    }
}
