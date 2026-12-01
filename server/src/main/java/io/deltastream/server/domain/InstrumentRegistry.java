package io.deltastream.server.domain;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** Static universe of (fictional) underlyings used by the demo book. */
@Component
public class InstrumentRegistry {
    private final List<Instrument> all = List.of(
            new Instrument(0, "NOVA", "Nova Semiconductor", "Technology", 182.40),
            new Instrument(1, "HALO", "Halo Health", "Healthcare", 64.10),
            new Instrument(2, "KITE", "Kite Logistics", "Industrials", 41.75),
            new Instrument(3, "ORCA", "Orca Energy", "Energy", 88.20),
            new Instrument(4, "LUMN", "Lumen Retail", "Consumer", 23.95),
            new Instrument(5, "BRIX", "Brix Materials", "Materials", 57.30),
            new Instrument(6, "PIKE", "Pike Financial", "Financials", 112.60),
            new Instrument(7, "SAGE", "Sage Software", "Technology", 301.15),
            new Instrument(8, "TIDE", "Tide Utilities", "Utilities", 35.40),
            new Instrument(9, "VEGA", "Vega Media", "Communication", 76.85),
            new Instrument(10, "WREN", "Wren Biotech", "Healthcare", 19.20),
            new Instrument(11, "ZEAL", "Zeal Motors", "Consumer", 144.05));

    public List<Instrument> all() {
        return all;
    }

    public Instrument byId(int id) {
        return all.get(id);
    }

    public Optional<Instrument> byTicker(String ticker) {
        String t = ticker.trim().toUpperCase(Locale.ROOT);
        return all.stream().filter(i -> i.ticker().equals(t)).findFirst();
    }

    public String ticker(int id) {
        return id >= 0 && id < all.size() ? all.get(id).ticker() : "#" + id;
    }
}
