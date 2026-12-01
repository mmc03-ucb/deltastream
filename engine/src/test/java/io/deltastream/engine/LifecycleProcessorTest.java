package io.deltastream.engine;

import io.deltastream.engine.core.ContractState;
import io.deltastream.engine.core.Engine;
import io.deltastream.engine.core.EngineConfig;
import io.deltastream.engine.core.LifecycleListener;
import io.deltastream.engine.journal.EventLog;
import io.deltastream.engine.model.Event;
import io.deltastream.engine.model.ProductType;
import io.deltastream.engine.util.Fixed;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static io.deltastream.engine.util.Fixed.money;
import static io.deltastream.engine.util.Fixed.price;
import static org.assertj.core.api.Assertions.assertThat;

/** Worked lifecycle examples with hand-computed expected cash flows. */
class LifecycleProcessorTest {
    private static final int D0 = 20_460; // epoch day
    private final List<String> rejections = new ArrayList<>();
    private Engine engine;

    @BeforeEach
    void setUp() {
        engine = new Engine(EngineConfig.builder().partitions(2).threaded(false).build(), EventLog.NONE,
                new LifecycleListener() {
                    @Override
                    public void onRejected(Event e, String reason) {
                        rejections.add(reason);
                    }
                });
        engine.submit(Event.rateFix(Fixed.ratePct(5.00), D0));
    }

    @Test
    void equitySwapLongFullLifecycle() {
        // client long 1,000 shares @ 100.00, spread 50bp => pays 5.50% on $100,000
        engine.submit(Event.bookTrade(1, 9, 3, ProductType.EQUITY_SWAP, 1_000, price(100), Fixed.bps(50), D0));
        engine.submit(Event.accrue(D0 + 29, 30));
        ContractState c = engine.contract(1);
        assertThat(c.accruedFinancing).isEqualTo(-money(100_000 * 0.055 * 30 / 360)); // -458.333333
        assertThat(c.accruedFinancing).isEqualTo(-458_333_333L);

        // mark then reset at 110: performance 10,000 settled, financing settled, strike moves to 110
        engine.submit(Event.marketClose(3, price(110), D0 + 29));
        assertThat(c.unrealizedPnl()).isEqualTo(money(10_000));
        engine.submit(Event.reset(1, price(110), D0 + 30));
        assertThat(c.realizedPnl).isEqualTo(money(10_000));
        assertThat(c.settledFinancing).isEqualTo(-458_333_333L);
        assertThat(c.accruedFinancing).isZero();
        assertThat(c.notional()).isEqualTo(money(110_000));
        assertThat(c.resets).isEqualTo(1);

        // $2.00 dividend: long swap receives 85% => 1,700
        engine.submit(Event.dividend(3, price(2), D0 + 31));
        assertThat(c.dividends).isEqualTo(money(1_700));

        // accrue 10 days on the new notional, then unwind 40% at 120: perf 400 * 10 = 4,000, 40% of accrual settled
        engine.submit(Event.accrue(D0 + 40, 10));
        long accrued = c.accruedFinancing;
        assertThat(accrued).isEqualTo(-money(110_000 * 0.055 * 10 / 360)); // -168.055556
        engine.submit(Event.unwind(1, 400, price(120), D0 + 41));
        assertThat(c.qty).isEqualTo(600);
        assertThat(c.realizedPnl).isEqualTo(money(14_000));
        assertThat(c.settledFinancing).isEqualTo(-458_333_333L + Fixed.mulDiv(accrued, 400, 1_000));
        assertThat(c.isOpen()).isTrue();

        // close the rest: all remaining accrual is settled, contract closes, further events are rejected
        engine.submit(Event.unwind(1, 600, price(115), D0 + 42));
        assertThat(c.qty).isZero();
        assertThat(c.accruedFinancing).isZero();
        assertThat(c.status).isEqualTo(ContractState.CLOSED);
        assertThat(c.realizedPnl).isEqualTo(money(14_000 + 600 * 5));
        engine.submit(Event.reset(1, price(100), D0 + 43));
        assertThat(rejections).containsExactly("contract is closed");
    }

    @Test
    void shortSwapReceivesBenchmarkMinusSpreadAndPaysFullDividend() {
        engine.submit(Event.bookTrade(2, 9, 4, ProductType.EQUITY_SWAP, -500, price(50), Fixed.bps(100), D0));
        engine.submit(Event.accrue(D0, 1));
        ContractState c = engine.contract(2);
        // receives (5.00% - 1.00%) on $25,000 for 1 day = 2.777778
        assertThat(c.accruedFinancing).isEqualTo(2_777_778L);
        engine.submit(Event.dividend(4, price(1), D0 + 1));
        assertThat(c.dividends).isEqualTo(-money(500));
        engine.submit(Event.marketClose(4, price(45), D0 + 1));
        assertThat(c.unrealizedPnl()).isEqualTo(money(2_500));
    }

    @Test
    void cfdChargesFinancingDailyAndRejectsResets() {
        engine.submit(Event.bookTrade(3, 9, 5, ProductType.CFD, 200, price(10), Fixed.bps(250), D0));
        engine.submit(Event.accrue(D0, 3));
        ContractState c = engine.contract(3);
        assertThat(c.accruedFinancing).isZero();
        assertThat(c.settledFinancing).isEqualTo(-money(2_000 * 0.075 * 3 / 360)); // -1.25
        engine.submit(Event.reset(3, price(11), D0 + 1));
        engine.submit(Event.dividend(5, price(0.5), D0 + 1));
        assertThat(c.dividends).isEqualTo(money(100)); // CFD long: 100% pass-through by default
        assertThat(rejections).containsExactly("CFDs do not reset");
        assertThat(engine.rejected()).isEqualTo(1);
    }

    @Test
    void invalidCommandsAreRejectedDeterministically() {
        engine.submit(Event.bookTrade(4, 9, 6, ProductType.EQUITY_SWAP, 100, price(10), 0, D0));
        engine.submit(Event.bookTrade(4, 9, 6, ProductType.EQUITY_SWAP, 100, price(10), 0, D0));
        engine.submit(Event.unwind(4, 101, price(10), D0));
        engine.submit(Event.unwind(999, 1, price(10), D0));
        engine.submit(Event.bookTrade(5, 9, 6, ProductType.EQUITY_SWAP, 0, price(10), 0, D0));
        assertThat(rejections).containsExactly("duplicate contract id", "unwind quantity exceeds open quantity",
                "unknown contract", "invalid trade: qty must be non-zero and price positive");
        assertThat(engine.contract(4).qty).isEqualTo(100);
    }

    @Test
    void contractsAreRoutedToTheirInstrumentsPartition() {
        engine.submit(Event.bookTrade(10, 1, 7, ProductType.EQUITY_SWAP, 1, price(1), 0, D0));
        engine.submit(Event.bookTrade(11, 1, 8, ProductType.EQUITY_SWAP, 1, price(1), 0, D0));
        long[] perPartition = engine.processedPerPartition();
        // rate fix (broadcast) reached both partitions; each booking landed on exactly one
        assertThat(perPartition[0] + perPartition[1]).isEqualTo(2 + 2);
        assertThat(engine.partitionOf(7)).isNotEqualTo(engine.partitionOf(8));
    }
}
