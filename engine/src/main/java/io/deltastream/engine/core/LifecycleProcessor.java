package io.deltastream.engine.core;

import io.deltastream.engine.model.Event;
import io.deltastream.engine.model.EventType;
import io.deltastream.engine.util.Fixed;
import io.deltastream.engine.util.LongObjectHashMap;

import java.util.Arrays;

/**
 * Deterministic state machine for the contracts of one partition. Single-threaded by construction: only the owning
 * partition thread (or the sequencer, in inline mode) calls {@link #process(Event)}. Given the same ordered input it
 * always produces the same state, which is what makes journal replay exact.
 *
 * <p>Steady-state lifecycle events (marks, accruals, resets, dividends, unwinds) do not allocate. Booking allocates
 * the new {@link ContractState} and may grow the maps.
 */
public final class LifecycleProcessor {
    private final EngineConfig config;
    private final LifecycleListener listener;
    private final LongObjectHashMap<ContractState> contracts;
    private ContractState[] all;
    private int count;
    private ContractState[] byInstrument = new ContractState[64];
    private long benchmarkRate;

    private long processed;
    private long contractUpdates;
    private long rejected;

    public LifecycleProcessor(EngineConfig config, LifecycleListener listener) {
        this.config = config;
        this.listener = listener;
        int expected = Math.max(16, config.expectedContracts() / config.partitions());
        this.contracts = new LongObjectHashMap<>(expected);
        this.all = new ContractState[expected];
    }

    public void process(Event e) {
        processed++;
        switch (e.type) {
            case EventType.BOOK_TRADE -> book(e);
            case EventType.MARKET_CLOSE -> mark(e);
            case EventType.RATE_FIX -> benchmarkRate = e.value;
            case EventType.ACCRUE -> accrue(e);
            case EventType.RESET -> reset(e);
            case EventType.DIVIDEND -> dividend(e);
            case EventType.UNWIND -> unwind(e);
            default -> reject(e, "unknown event type");
        }
    }

    private void book(Event e) {
        if (contracts.get(e.contractId) != null) {
            reject(e, "duplicate contract id");
            return;
        }
        if (e.qty == 0 || e.price <= 0 || e.instrumentId < 0) {
            reject(e, "invalid trade: qty must be non-zero and price positive");
            return;
        }
        if (e.product != io.deltastream.engine.model.ProductType.EQUITY_SWAP
                && e.product != io.deltastream.engine.model.ProductType.CFD) {
            reject(e, "unknown product");
            return;
        }
        ContractState c = new ContractState(e.contractId, e.accountId, e.instrumentId, e.product, e.qty, e.price,
                e.value, e.date);
        c.lastSeq = e.seq;
        contracts.put(e.contractId, c);
        if (count == all.length) {
            all = Arrays.copyOf(all, count << 1);
        }
        all[count++] = c;
        if (e.instrumentId >= byInstrument.length) {
            byInstrument = Arrays.copyOf(byInstrument, Math.max(e.instrumentId + 1, byInstrument.length << 1));
        }
        c.nextOnInstrument = byInstrument[e.instrumentId];
        byInstrument[e.instrumentId] = c;
        contractUpdates++;
        listener.onBooked(e, c);
    }

    private ContractState headFor(int instrumentId) {
        return (instrumentId >= 0 && instrumentId < byInstrument.length) ? byInstrument[instrumentId] : null;
    }

    private void mark(Event e) {
        for (ContractState c = headFor(e.instrumentId); c != null; c = c.nextOnInstrument) {
            if (c.status == ContractState.OPEN) {
                c.lastPrice = e.price;
                c.lastEventDate = e.date;
                c.lastSeq = e.seq;
                contractUpdates++;
                listener.onMark(e, c);
            }
        }
    }

    private void accrue(Event e) {
        final long benchmark = benchmarkRate;
        final ContractState[] cs = all;
        for (int i = 0, n = count; i < n; i++) {
            ContractState c = cs[i];
            if (c.status != ContractState.OPEN || c.tradeDate > e.date) {
                continue;
            }
            long rate = c.qty > 0 ? benchmark + c.spread : benchmark - c.spread;
            long amount = Fixed.financing(c.notional(), rate, e.days);
            if (c.isSwap()) {
                c.accruedFinancing += amount;
            } else {
                c.settledFinancing += amount; // CFD financing is charged daily
            }
            c.lastEventDate = e.date;
            c.lastSeq = e.seq;
            contractUpdates++;
            listener.onFinancing(e, c, amount, rate);
        }
    }

    private void reset(Event e) {
        ContractState c = contracts.get(e.contractId);
        if (c == null) {
            reject(e, "unknown contract");
            return;
        }
        if (c.status != ContractState.OPEN) {
            reject(e, "contract is closed");
            return;
        }
        if (!c.isSwap()) {
            reject(e, "CFDs do not reset");
            return;
        }
        if (e.price <= 0) {
            reject(e, "reset price must be positive");
            return;
        }
        long performance = Math.multiplyExact(c.qty, e.price - c.resetPrice);
        long financing = c.accruedFinancing;
        c.realizedPnl += performance;
        c.settledFinancing += financing;
        c.accruedFinancing = 0;
        c.resetPrice = e.price;
        c.lastPrice = e.price;
        c.lastResetDate = e.date;
        c.lastEventDate = e.date;
        c.resets++;
        c.lastSeq = e.seq;
        contractUpdates++;
        listener.onReset(e, c, performance, financing);
    }

    private void dividend(Event e) {
        for (ContractState c = headFor(e.instrumentId); c != null; c = c.nextOnInstrument) {
            if (c.status != ContractState.OPEN || c.tradeDate > e.date) {
                continue;
            }
            long gross = Math.multiplyExact(c.qty, e.value);
            long share;
            if (c.qty > 0) {
                share = c.isSwap() ? config.swapDividendPassThrough() : config.cfdDividendPassThrough();
            } else {
                share = Fixed.RATE_SCALE; // shorts pay the full manufactured dividend
            }
            long amount = Fixed.applyRatio(gross, share);
            c.dividends += amount;
            c.lastEventDate = e.date;
            c.lastSeq = e.seq;
            contractUpdates++;
            listener.onDividend(e, c, amount);
        }
    }

    private void unwind(Event e) {
        ContractState c = contracts.get(e.contractId);
        if (c == null) {
            reject(e, "unknown contract");
            return;
        }
        if (c.status != ContractState.OPEN) {
            reject(e, "contract is closed");
            return;
        }
        long open = Math.abs(c.qty);
        if (e.qty <= 0 || e.qty > open) {
            reject(e, "unwind quantity exceeds open quantity");
            return;
        }
        if (e.price <= 0) {
            reject(e, "unwind price must be positive");
            return;
        }
        long signedClose = c.qty > 0 ? e.qty : -e.qty;
        long performance = Math.multiplyExact(signedClose, e.price - c.resetPrice);
        long financing = (e.qty == open) ? c.accruedFinancing : Fixed.mulDiv(c.accruedFinancing, e.qty, open);
        c.realizedPnl += performance;
        c.settledFinancing += financing;
        c.accruedFinancing -= financing;
        c.qty -= signedClose;
        c.lastPrice = e.price;
        c.lastEventDate = e.date;
        c.lastSeq = e.seq;
        if (c.qty == 0) {
            c.status = ContractState.CLOSED;
        }
        contractUpdates++;
        listener.onUnwind(e, c, e.qty, performance, financing);
    }

    private void reject(Event e, String reason) {
        rejected++;
        listener.onRejected(e, reason);
    }

    public ContractState contract(long id) {
        return contracts.get(id);
    }

    /** Visits every contract in booking order. Only safe while the partition is quiescent. */
    public void forEach(java.util.function.Consumer<ContractState> action) {
        for (int i = 0; i < count; i++) {
            action.accept(all[i]);
        }
    }

    public int contractCount() {
        return count;
    }

    public long processed() {
        return processed;
    }

    public long contractUpdates() {
        return contractUpdates;
    }

    public long rejected() {
        return rejected;
    }

    public long benchmarkRate() {
        return benchmarkRate;
    }
}
