package io.deltastream.server.recon;

import io.deltastream.engine.core.ContractState;
import io.deltastream.engine.model.ProductType;
import io.deltastream.engine.util.Fixed;
import io.deltastream.server.domain.CashFlow;
import io.deltastream.server.domain.CashFlowType;
import io.deltastream.server.domain.EngineService;
import io.deltastream.server.domain.InstrumentRegistry;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Generates a counterparty statement for the settled cash flows of the demo book (with a set of realistic, labelled
 * breaks injected) and reconciles it against our own projection. The labels are the ground truth used to evaluate the
 * investigation agent; they are never exposed through the agent's tools.
 */
public class ReconService {
    /** Statements are reported in cents. */
    private static final long CENT = Fixed.MONEY_SCALE / 100;
    private static final long TOLERANCE = CENT;

    private final EngineService engine;
    private final InstrumentRegistry instruments;
    private final int statementDate;
    private final Map<String, Long> statement = new LinkedHashMap<>();
    private final Map<String, RootCause> truth = new LinkedHashMap<>();
    private final Map<String, Break> breaks = new LinkedHashMap<>();

    public ReconService(EngineService engine, InstrumentRegistry instruments, LocalDate statementDate) {
        this.engine = engine;
        this.instruments = instruments;
        this.statementDate = (int) statementDate.toEpochDay();
        buildStatement();
        reconcile();
    }

    static String key(long contractId, int date, CashFlowType type) {
        return contractId + "|" + date + "|" + type;
    }

    private static long cents(double micros) {
        return Math.round(micros / CENT) * CENT;
    }

    private void buildStatement() {
        List<CashFlow> settled = engine.projection().allSettled().stream()
                .filter(f -> f.date() <= statementDate).toList();
        Map<String, Double> theirs = new LinkedHashMap<>();
        for (CashFlow f : settled) {
            theirs.merge(key(f.contractId(), f.date(), f.type()), (double) f.amount(), Double::sum);
        }
        Set<Long> used = new HashSet<>();

        // 1. dividend pass-through: counterparty paid the gross dividend to a long swap holder
        pick(settled, used, f -> f.type() == CashFlowType.DIVIDEND && f.amount() > 0 && isSwap(f), f -> {
            theirs.put(key(f), (double) Math.multiplyExact(f.qty(), f.price()));
            return RootCause.DIVIDEND_PASS_THROUGH;
        });
        // 2. missed dividend on the counterparty side
        pick(settled, used, f -> f.type() == CashFlowType.DIVIDEND, f -> {
            theirs.remove(key(f));
            return RootCause.MISSING_CASHFLOW;
        });
        // 3. financing spread +25bp on a reset
        pick(settled, used, f -> f.type() == CashFlowType.RESET_FINANCING && f.amount() != 0 && f.qty() > 0 && !unwoundBefore(f),
                f -> {
                    theirs.put(key(f), financingWithSpreadShift(f, Fixed.bps(25)));
                    return RootCause.FINANCING_SPREAD;
                });
        // 4. ACT/365 instead of ACT/360
        pick(settled, used, f -> f.type() == CashFlowType.RESET_FINANCING && f.amount() != 0 && !unwoundBefore(f),
                f -> {
            theirs.put(key(f), f.amount() * 360.0 / 365.0);
            return RootCause.DAY_COUNT_CONVENTION;
        });
        // 5. stale reset price (previous business day's close) on a long
        pick(settled, used, f -> f.type() == CashFlowType.RESET_PERFORMANCE && f.qty() > 0 && staleClose(f) != null,
                f -> {
                    theirs.put(key(f), (double) f.qty() * (staleClose(f) - f.strike()));
                    return RootCause.RESET_PRICE;
                });
        // 6. unwind performance on the wrong quantity
        pick(settled, used, f -> f.type() == CashFlowType.UNWIND_PERFORMANCE && f.price() != f.strike(), f -> {
            long sign = Long.signum(f.amount()) * Long.signum(f.price() - f.strike());
            long wrongQty = f.qty() + 250;
            theirs.put(key(f), (double) sign * wrongQty * (f.price() - f.strike()));
            return RootCause.UNWIND_QUANTITY;
        });
        // 7. stale reset price on a short
        pick(settled, used, f -> f.type() == CashFlowType.RESET_PERFORMANCE && f.qty() < 0 && staleClose(f) != null,
                f -> {
                    theirs.put(key(f), (double) f.qty() * (staleClose(f) - f.strike()));
                    return RootCause.RESET_PRICE;
                });
        // 8. financing spread on a short (counterparty paid 10bp less)
        pick(settled, used, f -> f.type() == CashFlowType.RESET_FINANCING && f.amount() != 0 && f.qty() < 0 && !unwoundBefore(f),
                f -> {
                    theirs.put(key(f), financingWithSpreadShift(f, Fixed.bps(10)));
                    return RootCause.FINANCING_SPREAD;
                });

        theirs.forEach((k, v) -> statement.put(k, cents(v)));
    }

    private static String key(CashFlow f) {
        return key(f.contractId(), f.date(), f.type());
    }

    private boolean isSwap(CashFlow f) {
        ContractState c = engine.contract(f.contractId());
        return c != null && c.product == ProductType.EQUITY_SWAP;
    }

    private boolean unwoundBefore(CashFlow f) {
        return engine.projection().flows(f.contractId()).stream()
                .anyMatch(x -> x.type() == CashFlowType.UNWIND_FINANCING && x.seq() < f.seq());
    }

    private Long staleClose(CashFlow f) {
        ContractState c = engine.contract(f.contractId());
        var prior = engine.closes(c.instrumentId).lowerEntry(f.date());
        return prior == null || prior.getValue() == f.price() ? null : prior.getValue();
    }

    /** Re-prices every daily accrual of the reset period with the spread widened by {@code shift}. */
    private double financingWithSpreadShift(CashFlow reset, long shift) {
        List<CashFlow> flows = engine.projection().flows(reset.contractId());
        long lastSettlementSeq = 0;
        for (CashFlow f : flows) {
            if (f.seq() < reset.seq() && f.type() == CashFlowType.RESET_FINANCING) {
                lastSettlementSeq = f.seq();
            }
        }
        double total = 0;
        for (CashFlow f : flows) {
            if (f.type() == CashFlowType.FINANCING_ACCRUAL && f.seq() > lastSettlementSeq && f.seq() < reset.seq()) {
                long shiftedRate = f.qty() > 0 ? f.rate() + shift : f.rate() - shift;
                total += (double) f.amount() * shiftedRate / f.rate();
            }
        }
        return total;
    }

    private interface Injection {
        RootCause apply(CashFlow f);
    }

    private void pick(List<CashFlow> flows, Set<Long> used, Predicate<CashFlow> eligible, Injection injection) {
        for (CashFlow f : flows) {
            if (!used.contains(f.contractId()) && eligible.test(f)) {
                used.add(f.contractId());
                truth.put(key(f), injection.apply(f));
                return;
            }
        }
    }

    private synchronized void reconcile() {
        Map<String, Long> ours = new LinkedHashMap<>();
        Map<String, CashFlow> sample = new LinkedHashMap<>();
        for (CashFlow f : engine.projection().allSettled()) {
            if (f.date() <= statementDate) {
                ours.merge(key(f), f.amount(), Long::sum);
                sample.putIfAbsent(key(f), f);
            }
        }
        Set<String> keys = new java.util.TreeSet<>(java.util.Comparator.comparingLong((String k) -> {
            CashFlow f = sample.get(k);
            return f == null ? Long.MAX_VALUE : f.seq();
        }).thenComparing(k -> k));
        keys.addAll(ours.keySet());
        keys.addAll(statement.keySet());
        int n = 0;
        breaks.clear();
        for (String k : keys) {
            long o = ours.getOrDefault(k, 0L);
            long t = statement.getOrDefault(k, 0L);
            boolean oneSided = ours.containsKey(k) != statement.containsKey(k);
            if (Math.abs(o - t) <= TOLERANCE && !oneSided) {
                continue;
            }
            if (oneSided && Math.abs(o - t) <= TOLERANCE) {
                continue; // zero-amount line present on one side only (e.g. a zero financing settlement)
            }
            String[] parts = k.split("\\|");
            long contractId = Long.parseLong(parts[0]);
            ContractState c = engine.contract(contractId);
            String id = String.format("BRK-%03d", ++n);
            breaks.put(id, new Break(id, contractId, instruments.ticker(c.instrumentId), ProductType.name(c.product),
                    sideOf(contractId), LocalDate.ofEpochDay(Integer.parseInt(parts[1])).toString(), parts[2],
                    money(o), money(t), money(o - t), "OPEN", null));
            truthById.put(id, truth.getOrDefault(k, RootCause.UNKNOWN));
        }
    }

    private final Map<String, RootCause> truthById = new LinkedHashMap<>();

    private String sideOf(long contractId) {
        var flows = engine.projection().flows(contractId);
        long bookedQty = flows.isEmpty() ? 0 : flows.get(0).qty();
        return bookedQty >= 0 ? "LONG" : "SHORT";
    }

    static double money(long micros) {
        return Math.round(micros / (double) CENT) / 100.0;
    }

    public synchronized List<Break> breaks() {
        return new ArrayList<>(breaks.values());
    }

    public synchronized Break get(String id) {
        return breaks.get(id);
    }

    public synchronized void record(Finding f) {
        Break b = breaks.get(f.breakId());
        if (b != null) {
            breaks.put(b.id(), b.withFinding(f));
        }
    }

    /** Ground truth for evaluation only. Not reachable from the agent's tools. */
    public synchronized RootCause groundTruth(String breakId) {
        return truthById.get(breakId);
    }

    public synchronized Long statementAmount(long contractId, int date, CashFlowType type) {
        return statement.get(key(contractId, date, type));
    }

    public int statementDate() {
        return statementDate;
    }
}
