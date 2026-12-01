package io.deltastream.server.domain;

import io.deltastream.engine.core.ContractState;
import io.deltastream.engine.core.LifecycleListener;
import io.deltastream.engine.model.Event;
import io.deltastream.engine.model.EventType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Read-side projection (CQRS): records each contract's derived cash flows as partitions emit them. Each contract's
 * list is appended by exactly one partition thread; readers query after the engine is quiescent.
 */
public final class Projection implements LifecycleListener {
    private final Map<Long, List<CashFlow>> flows = new ConcurrentHashMap<>();
    private final List<Rejection> rejections = new CopyOnWriteArrayList<>();

    public record Rejection(long seq, String type, long contractId, String reason) {
    }

    private void add(Event e, ContractState c, CashFlowType t, long amount, long rate, long qty, long price,
                     long strike) {
        add(e, c, t, amount, rate, qty, price, strike, 0);
    }

    private void add(Event e, ContractState c, CashFlowType t, long amount, long rate, long qty, long price,
                     long strike, int days) {
        flows.computeIfAbsent(c.contractId, k -> Collections.synchronizedList(new ArrayList<>()))
                .add(new CashFlow(e.seq, e.date, c.contractId, t, amount, rate, qty, price, strike, c.notional(), days));
    }

    @Override
    public void onBooked(Event e, ContractState c) {
        add(e, c, CashFlowType.BOOKED, 0, c.spread, c.qty, c.entryPrice, c.entryPrice);
    }

    @Override
    public void onFinancing(Event e, ContractState c, long amount, long effectiveRate) {
        add(e, c, c.isSwap() ? CashFlowType.FINANCING_ACCRUAL : CashFlowType.FINANCING_CHARGE, amount, effectiveRate,
                c.qty, c.resetPrice, c.resetPrice, e.days);
    }

    @Override
    public void onReset(Event e, ContractState c, long performance, long financingSettled) {
        long previousStrike = e.price - (c.qty == 0 ? 0 : performance / c.qty);
        add(e, c, CashFlowType.RESET_PERFORMANCE, performance, 0, c.qty, e.price, previousStrike);
        add(e, c, CashFlowType.RESET_FINANCING, financingSettled, 0, c.qty, e.price, previousStrike);
    }

    @Override
    public void onDividend(Event e, ContractState c, long amount) {
        add(e, c, CashFlowType.DIVIDEND, amount, 0, c.qty, e.value, c.resetPrice);
    }

    @Override
    public void onUnwind(Event e, ContractState c, long closedQty, long performance, long financingSettled) {
        add(e, c, CashFlowType.UNWIND_PERFORMANCE, performance, 0, closedQty, e.price, c.resetPrice);
        add(e, c, CashFlowType.UNWIND_FINANCING, financingSettled, 0, closedQty, e.price, c.resetPrice);
    }

    @Override
    public void onRejected(Event e, String reason) {
        rejections.add(new Rejection(e.seq, EventType.name(e.type), e.contractId, reason));
    }

    public List<CashFlow> flows(long contractId) {
        List<CashFlow> l = flows.get(contractId);
        if (l == null) {
            return List.of();
        }
        synchronized (l) {
            return List.copyOf(l);
        }
    }

    public List<CashFlow> allSettled() {
        List<CashFlow> out = new ArrayList<>();
        for (List<CashFlow> l : flows.values()) {
            synchronized (l) {
                for (CashFlow f : l) {
                    if (f.type().settled) {
                        out.add(f);
                    }
                }
            }
        }
        out.sort((a, b) -> Long.compare(a.seq(), b.seq()));
        return out;
    }

    public List<Rejection> rejections() {
        return List.copyOf(rejections);
    }
}
