package io.deltastream.engine;

import io.deltastream.engine.core.ContractState;
import io.deltastream.engine.core.Engine;
import io.deltastream.engine.core.EngineConfig;
import io.deltastream.engine.core.LifecycleListener;
import io.deltastream.engine.journal.EventLog;
import io.deltastream.engine.model.Event;
import io.deltastream.engine.sim.WorkloadGenerator;
import org.junit.jupiter.api.Test;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every emitted cash-flow effect, summed per contract, must equal what the contract state says it has paid and
 * accrued. Catches double-counting or dropped amounts across resets and partial unwinds.
 */
class LedgerInvariantTest {

    @Test
    void emittedEffectsReconcileWithContractState() {
        ConcurrentHashMap<Long, AtomicLong> financing = new ConcurrentHashMap<>();
        ConcurrentHashMap<Long, AtomicLong> performance = new ConcurrentHashMap<>();
        ConcurrentHashMap<Long, AtomicLong> dividends = new ConcurrentHashMap<>();
        LifecycleListener ledger = new LifecycleListener() {
            private void add(ConcurrentHashMap<Long, AtomicLong> m, long id, long v) {
                m.computeIfAbsent(id, k -> new AtomicLong()).addAndGet(v);
            }

            @Override
            public void onFinancing(Event e, ContractState c, long amount, long rate) {
                add(financing, c.contractId, amount);
            }

            @Override
            public void onReset(Event e, ContractState c, long perf, long fin) {
                add(performance, c.contractId, perf);
            }

            @Override
            public void onUnwind(Event e, ContractState c, long q, long perf, long fin) {
                add(performance, c.contractId, perf);
            }

            @Override
            public void onDividend(Event e, ContractState c, long amount) {
                add(dividends, c.contractId, amount);
            }
        };
        try (Engine engine = new Engine(EngineConfig.builder().partitions(4).build(), EventLog.NONE, ledger)
                .start()) {
            WorkloadGenerator gen = new WorkloadGenerator(WorkloadGenerator.Params.defaults().withSize(100, 3_000, 45));
            Event e = new Event();
            while (gen.next(e)) {
                engine.submit(e);
            }
            engine.awaitQuiescent();
            assertThat(engine.contracts()).hasSizeGreaterThan(3_000);
            for (ContractState c : engine.contracts()) {
                long fin = financing.getOrDefault(c.contractId, new AtomicLong()).get();
                assertThat(c.accruedFinancing + c.settledFinancing).as("financing %d", c.contractId).isEqualTo(fin);
                assertThat(c.realizedPnl).isEqualTo(performance.getOrDefault(c.contractId, new AtomicLong()).get());
                assertThat(c.dividends).isEqualTo(dividends.getOrDefault(c.contractId, new AtomicLong()).get());
                if (!c.isOpen()) {
                    assertThat(c.accruedFinancing).isZero();
                    assertThat(c.qty).isZero();
                }
            }
        }
    }
}
