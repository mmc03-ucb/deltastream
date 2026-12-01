package io.deltastream.engine.sim;

import io.deltastream.engine.model.Event;
import io.deltastream.engine.model.EventType;
import io.deltastream.engine.model.ProductType;
import io.deltastream.engine.util.Fixed;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.SplittableRandom;

/**
 * Deterministic (seeded) generator of a realistic Delta One lifecycle stream, produced one event at a time into a
 * caller-supplied {@link Event} so a benchmark can generate on the fly without allocating.
 *
 * <p>Each business day: benchmark rate fix, new trades, partial/full unwinds, scheduled swap resets, dividends,
 * market closes for every instrument, then the end-of-day financing accrual (3 days over a weekend). It tracks the
 * open book so the stream it emits is (almost always) valid.
 */
public final class WorkloadGenerator {

    public record Params(int instruments, int initialContracts, int maxContracts, int days, long seed,
                         int newTradesPerDay, double unwindProbability, double dividendProbability,
                         double swapShare, int resetCycleDays, boolean endOfDay, LocalDate startDate) {

        public static Params defaults() {
            return new Params(500, 20_000, 200_000, 60, 42L, 400, 0.01, 0.004, 0.7, 21, true,
                    LocalDate.of(2026, 1, 5));
        }

        public Params withSize(int instruments, int contracts, int days) {
            return new Params(instruments, contracts, Math.max(maxContracts, contracts + newTradesPerDay * days + 1),
                    days, seed, newTradesPerDay, unwindProbability, dividendProbability, swapShare, resetCycleDays,
                    endOfDay, startDate);
        }

        public Params withSeed(long s) {
            return new Params(instruments, initialContracts, maxContracts, days, s, newTradesPerDay,
                    unwindProbability, dividendProbability, swapShare, resetCycleDays, endOfDay, startDate);
        }

        public Params withEndOfDay(boolean eod) {
            return new Params(instruments, initialContracts, maxContracts, days, seed, newTradesPerDay,
                    unwindProbability, dividendProbability, swapShare, resetCycleDays, eod, startDate);
        }
    }

    private enum Phase { BOOK_INITIAL, RATE, TRADES, UNWINDS, RESETS, DIVIDENDS, CLOSES, ACCRUE, DONE }

    private final Params p;
    private final SplittableRandom rnd;
    private final long[] price; // per instrument
    private final int[] cInstrument;
    private final long[] cOpenQty; // signed
    private final byte[] cProduct;
    private int contracts;
    private long nextContractId = 1;

    private Phase phase;
    private int day;
    private int epochDay;
    private int prevEpochDay;
    private int cursor;
    private int remaining;
    private long rate = Fixed.ratePct(4.30);
    private long produced;

    public WorkloadGenerator(Params params) {
        this.p = params;
        this.rnd = new SplittableRandom(params.seed());
        this.price = new long[params.instruments()];
        for (int i = 0; i < price.length; i++) {
            price[i] = Fixed.price(20 + rnd.nextDouble() * 480);
        }
        int cap = params.maxContracts() + 1;
        this.cInstrument = new int[cap];
        this.cOpenQty = new long[cap];
        this.cProduct = new byte[cap];
        LocalDate d = params.startDate();
        while (isWeekend(d)) {
            d = d.plusDays(1);
        }
        this.epochDay = (int) d.toEpochDay();
        this.prevEpochDay = epochDay - 1;
        this.phase = Phase.BOOK_INITIAL;
        this.remaining = params.initialContracts();
    }

    private static boolean isWeekend(LocalDate d) {
        return d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY;
    }

    public long produced() {
        return produced;
    }

    public int openContractsTracked() {
        return contracts;
    }

    /** Fills {@code e} with the next event. Returns false when the simulation is over. */
    public boolean next(Event e) {
        while (true) {
            switch (phase) {
                case BOOK_INITIAL -> {
                    if (remaining > 0 && contracts < p.maxContracts()) {
                        remaining--;
                        book(e);
                        return emit(e);
                    }
                    startDay();
                }
                case RATE -> {
                    phase = Phase.TRADES;
                    remaining = p.newTradesPerDay();
                    if (p.endOfDay()) {
                        rate = Math.max(0, rate + (long) ((rnd.nextDouble() - 0.5) * Fixed.bps(4)));
                        e.clear();
                        e.type = EventType.RATE_FIX;
                        e.value = rate;
                        e.date = epochDay;
                        return emit(e);
                    }
                }
                case TRADES -> {
                    if (remaining > 0 && contracts < p.maxContracts()) {
                        remaining--;
                        book(e);
                        return emit(e);
                    }
                    phase = Phase.UNWINDS;
                    remaining = (int) Math.round(contracts * p.unwindProbability());
                }
                case UNWINDS -> {
                    if (remaining > 0) {
                        remaining--;
                        if (unwind(e)) {
                            return emit(e);
                        }
                        continue;
                    }
                    phase = Phase.RESETS;
                    cursor = 1 + (day % p.resetCycleDays());
                }
                case RESETS -> {
                    while (cursor <= contracts) {
                        int c = cursor;
                        cursor += p.resetCycleDays();
                        if (cProduct[c] == ProductType.EQUITY_SWAP && cOpenQty[c] != 0) {
                            e.clear();
                            e.type = EventType.RESET;
                            e.contractId = c;
                            e.price = price[cInstrument[c]];
                            e.date = epochDay;
                            return emit(e);
                        }
                    }
                    phase = Phase.DIVIDENDS;
                    cursor = 0;
                }
                case DIVIDENDS -> {
                    while (cursor < p.instruments()) {
                        int i = cursor++;
                        if (rnd.nextDouble() < p.dividendProbability()) {
                            e.clear();
                            e.type = EventType.DIVIDEND;
                            e.instrumentId = i;
                            e.value = Math.max(1, price[i] / 200); // ~0.5% of price
                            e.date = epochDay;
                            return emit(e);
                        }
                    }
                    phase = Phase.CLOSES;
                    cursor = 0;
                }
                case CLOSES -> {
                    if (cursor < p.instruments()) {
                        int i = cursor++;
                        double ret = rnd.nextGaussian() * 0.018;
                        price[i] = Math.max(Fixed.price(1), Math.round(price[i] * (1 + ret)));
                        e.clear();
                        e.type = EventType.MARKET_CLOSE;
                        e.instrumentId = i;
                        e.price = price[i];
                        e.date = epochDay;
                        return emit(e);
                    }
                    phase = Phase.ACCRUE;
                }
                case ACCRUE -> {
                    int days = epochDay - prevEpochDay;
                    advanceDate();
                    if (p.endOfDay()) {
                        e.clear();
                        e.type = EventType.ACCRUE;
                        e.date = prevEpochDay;
                        e.days = days;
                        return emit(e);
                    }
                }
                case DONE -> {
                    return false;
                }
                default -> throw new IllegalStateException();
            }
        }
    }

    private boolean emit(Event e) {
        e.publishNanos = 0;
        e.seq = 0;
        produced++;
        return true;
    }

    private void startDay() {
        phase = day < p.days() ? Phase.RATE : Phase.DONE;
    }

    private void advanceDate() {
        prevEpochDay = epochDay;
        LocalDate d = LocalDate.ofEpochDay(epochDay).plusDays(1);
        while (isWeekend(d)) {
            d = d.plusDays(1);
        }
        epochDay = (int) d.toEpochDay();
        day++;
        startDay();
    }

    private void book(Event e) {
        int c = (int) nextContractId++;
        int inst = rnd.nextInt(p.instruments());
        long qty = (100 + rnd.nextInt(9_901)) * (rnd.nextDouble() < 0.8 ? 1 : -1);
        byte product = rnd.nextDouble() < p.swapShare() ? ProductType.EQUITY_SWAP : ProductType.CFD;
        contracts = c;
        cInstrument[c] = inst;
        cOpenQty[c] = qty;
        cProduct[c] = product;
        e.clear();
        e.type = EventType.BOOK_TRADE;
        e.contractId = c;
        e.accountId = 1 + rnd.nextInt(250);
        e.instrumentId = inst;
        e.product = product;
        e.qty = qty;
        e.price = price[inst];
        e.value = Fixed.bps(25 + rnd.nextInt(126)); // 25-150 bps spread
        e.date = epochDay;
    }

    private boolean unwind(Event e) {
        if (contracts == 0) {
            return false;
        }
        int c = 1 + rnd.nextInt(contracts);
        long open = Math.abs(cOpenQty[c]);
        if (open == 0) {
            return false;
        }
        long q = rnd.nextDouble() < 0.3 ? open : Math.max(1, (long) (open * (0.1 + rnd.nextDouble() * 0.5)));
        cOpenQty[c] += cOpenQty[c] > 0 ? -q : q;
        e.clear();
        e.type = EventType.UNWIND;
        e.contractId = c;
        e.qty = q;
        e.price = price[cInstrument[c]];
        e.date = epochDay;
        return true;
    }
}
