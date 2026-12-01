package io.deltastream.server.domain;

import io.deltastream.engine.model.Event;
import io.deltastream.engine.model.ProductType;
import io.deltastream.engine.util.Fixed;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Builds a deterministic demo book: ~40 swaps and CFDs across 12 underlyings, simulated over ~3 months of business days
 * with daily rate fixes and closes, monthly swap resets, dividends, partial and full unwinds and EOD accruals.
 */
public final class DemoSeeder {
    private static final Logger log = LoggerFactory.getLogger(DemoSeeder.class);
    public static final LocalDate START = LocalDate.of(2026, 9, 1);
    public static final LocalDate END = LocalDate.of(2026, 11, 27);

    private final EngineService svc;
    private final InstrumentRegistry instruments;
    private final Random rnd = new Random(20261201L);
    private final long[] px;
    private long rate = Fixed.ratePct(4.33);

    public DemoSeeder(EngineService svc, InstrumentRegistry instruments) {
        this.svc = svc;
        this.instruments = instruments;
        this.px = instruments.all().stream().mapToLong(i -> Fixed.price(i.initialPrice())).toArray();
    }

    private record Planned(int dayIndex, Runnable action) {
    }

    public void seed() {
        List<LocalDate> days = new ArrayList<>();
        for (LocalDate d = START; !d.isAfter(END); d = d.plusDays(1)) {
            if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY) {
                days.add(d);
            }
        }
        // dividends: (day index, instrument, gross per share)
        int[][] dividends = {{12, 3, 880_000}, {23, 6, 1_150_000}, {31, 8, 420_000}, {44, 0, 600_000},
                {52, 11, 900_000}};
        // unwinds: (day index, contract id, fraction in percent; 100 = full)
        int[][] unwinds = {{15, 3, 40}, {27, 7, 100}, {33, 12, 25}, {38, 5, 50}, {47, 18, 100}, {55, 9, 30},
                {58, 21, 60}};
        int prev = (int) days.get(0).toEpochDay() - 1;
        for (int di = 0; di < days.size(); di++) {
            LocalDate d = days.get(di);
            int date = (int) d.toEpochDay();
            rate = Math.max(Fixed.ratePct(3.5), rate + (long) (rnd.nextGaussian() * Fixed.bps(1.5)));
            svc.submit(Event.rateFix(rate, date));
            // new trades: a burst on day 0, then a trickle
            int newTrades = di == 0 ? 24 : (di % 4 == 0 ? 1 : 0);
            for (int t = 0; t < newTrades; t++) {
                book(date);
            }
            for (int[] u : unwinds) {
                if (u[0] == di) {
                    unwind(u[1], u[2], date);
                }
            }
            for (int[] dv : dividends) {
                if (dv[0] == di) {
                    svc.submit(Event.dividend(dv[1], dv[2], date));
                }
            }
            for (int i = 0; i < px.length; i++) {
                px[i] = Math.max(Fixed.price(1), Math.round(px[i] * (1 + rnd.nextGaussian() * 0.015 + 0.0004)));
                svc.submit(Event.marketClose(i, px[i], date));
            }
            // monthly resets on the first business day of each month (after day 0)
            if (di > 0 && d.getMonthValue() != days.get(di - 1).getMonthValue()) {
                for (var c : svc.contracts()) {
                    if (c.isOpen() && c.isSwap() && c.tradeDate < date) {
                        svc.submit(Event.reset(c.contractId, px[c.instrumentId], date));
                    }
                }
            }
            svc.submit(Event.accrue(date, date - prev));
            prev = date;
        }
        log.info("demo book seeded: {} contracts, {} events", svc.contracts().size(),
                svc.read(e -> e.lastSequence()));
    }

    private void book(int date) {
        int inst = rnd.nextInt(px.length);
        boolean swap = rnd.nextDouble() < 0.7;
        long qty = (long) (500 + rnd.nextInt(40) * 250) * (rnd.nextDouble() < 0.75 ? 1 : -1);
        long spread = Fixed.bps(25 + 5 * rnd.nextInt(20));
        long account = 101 + rnd.nextInt(6);
        long id = svc.allocateContractId();
        svc.submit(Event.bookTrade(id, account, inst, swap ? ProductType.EQUITY_SWAP : ProductType.CFD, qty, px[inst],
                spread, date));
    }

    private void unwind(long contractId, int pct, int date) {
        var c = svc.contract(contractId);
        if (c == null || !c.isOpen()) {
            return;
        }
        long open = Math.abs(c.qty);
        long q = pct >= 100 ? open : Math.max(1, open * pct / 100);
        svc.submit(Event.unwind(contractId, q, px[c.instrumentId], date));
    }
}
