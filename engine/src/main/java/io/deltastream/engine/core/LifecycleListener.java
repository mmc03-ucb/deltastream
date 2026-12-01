package io.deltastream.engine.core;

import io.deltastream.engine.model.Event;

/**
 * Callbacks for the derived effects of each lifecycle event (the "output" side of event sourcing). Invoked on the
 * owning partition thread. The default no-op implementation keeps the benchmark path allocation-free; the API layer
 * plugs in a recording projection.
 */
public interface LifecycleListener {
    LifecycleListener NO_OP = new LifecycleListener() {
    };

    default void onBooked(Event e, ContractState c) {
    }

    /** Financing for one accrual period (accrued for swaps, settled immediately for CFDs). */
    default void onFinancing(Event e, ContractState c, long amount, long effectiveRate) {
    }

    default void onReset(Event e, ContractState c, long performance, long financingSettled) {
    }

    default void onDividend(Event e, ContractState c, long amount) {
    }

    default void onUnwind(Event e, ContractState c, long closedQty, long performance, long financingSettled) {
    }

    default void onMark(Event e, ContractState c) {
    }

    default void onRejected(Event e, String reason) {
    }
}
