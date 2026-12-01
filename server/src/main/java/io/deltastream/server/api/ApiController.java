package io.deltastream.server.api;

import io.deltastream.engine.core.ContractState;
import io.deltastream.engine.core.Engine;
import io.deltastream.engine.core.EngineConfig;
import io.deltastream.engine.model.Event;
import io.deltastream.engine.model.EventType;
import io.deltastream.engine.model.ProductType;
import io.deltastream.engine.sim.WorkloadGenerator;
import io.deltastream.engine.util.Fixed;
import io.deltastream.server.agent.AgentService;
import io.deltastream.server.domain.CashFlow;
import io.deltastream.server.domain.EngineService;
import io.deltastream.server.domain.Instrument;
import io.deltastream.server.domain.InstrumentRegistry;
import io.deltastream.server.recon.Break;
import io.deltastream.server.recon.ReconService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

@RestController
@RequestMapping("/api")
public class ApiController {
    private final EngineService engine;
    private final ReconService recon;
    private final AgentService agent;
    private final InstrumentRegistry instruments;
    private final Random eodRandom = new Random(7);

    public ApiController(EngineService engine, ReconService recon, AgentService agent, InstrumentRegistry instruments) {
        this.engine = engine;
        this.recon = recon;
        this.agent = agent;
        this.instruments = instruments;
    }

    private static double usd(long micros) {
        return Math.round(micros / 10_000.0) / 100.0;
    }

    private static double px(long p) {
        return p / (double) Fixed.PRICE_SCALE;
    }

    private static String iso(int epochDay) {
        return LocalDate.ofEpochDay(epochDay).toString();
    }

    // ------------------------------------------------------------------------------------------- positions

    public record PositionRow(long contractId, long accountId, String ticker, String product, String side,
                              String status, long qty, double entryPrice, double strike, double lastPrice,
                              double notional, double unrealizedPnl, double realizedPnl, double dividends,
                              double financingSettled, double financingAccrued, double totalPnl, int resets,
                              double spreadBps, String tradeDate, String lastResetDate, long lastSeq) {
    }

    private PositionRow row(ContractState c, long bookedQty) {
        return new PositionRow(c.contractId, c.accountId, instruments.ticker(c.instrumentId),
                ProductType.name(c.product), bookedQty >= 0 ? "LONG" : "SHORT", c.isOpen() ? "OPEN" : "CLOSED",
                c.qty, px(c.entryPrice), px(c.resetPrice), px(c.lastPrice), usd(c.notional()),
                usd(c.unrealizedPnl()), usd(c.realizedPnl), usd(c.dividends), usd(c.settledFinancing),
                usd(c.accruedFinancing), usd(c.totalPnl()), c.resets, c.spread / (double) Fixed.bps(1),
                iso(c.tradeDate), iso(c.lastResetDate), c.lastSeq);
    }

    private long bookedQty(long contractId) {
        List<CashFlow> f = engine.projection().flows(contractId);
        return f.isEmpty() ? 0 : f.get(0).qty();
    }

    @GetMapping("/positions")
    public List<PositionRow> positions() {
        return engine.contracts().stream().map(c -> row(c, bookedQty(c.contractId))).toList();
    }

    @GetMapping("/summary")
    public Map<String, Object> summary() {
        List<ContractState> cs = engine.contracts();
        long gross = 0;
        long net = 0;
        long pnl = 0;
        long fin = 0;
        long div = 0;
        int open = 0;
        for (ContractState c : cs) {
            if (c.isOpen()) {
                open++;
                gross += Math.abs(c.qty * c.lastPrice);
                net += c.qty * c.lastPrice;
            }
            pnl += c.totalPnl();
            fin += c.settledFinancing + c.accruedFinancing;
            div += c.dividends;
        }
        EngineService.EngineStats s = engine.stats();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("contracts", cs.size());
        m.put("open", open);
        m.put("grossExposure", usd(gross));
        m.put("netExposure", usd(net));
        m.put("totalPnl", usd(pnl));
        m.put("financing", usd(fin));
        m.put("dividends", usd(div));
        m.put("lastSequence", s.lastSequence());
        m.put("digest", s.digest());
        m.put("journalBytes", s.journalBytes());
        m.put("businessDate", iso(engine.currentDate()));
        m.put("benchmarkRatePct", engine.rateFixes().isEmpty() ? 0
                : engine.rateFixes().lastEntry().getValue() / (double) Fixed.RATE_SCALE * 100);
        m.put("openBreaks", recon.breaks().stream().filter(b -> b.status().equals("OPEN")).count());
        m.put("partitions", s.partitions());
        m.put("agent", agent.status());
        return m;
    }

    @GetMapping("/contracts/{id}")
    public Map<String, Object> contract(@PathVariable long id) {
        ContractState c = engine.contract(id);
        if (c == null) {
            throw new IllegalArgumentException("no such contract " + id);
        }
        List<Map<String, Object>> flows = new ArrayList<>();
        for (CashFlow f : engine.projection().flows(id)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("seq", f.seq());
            m.put("date", iso(f.date()));
            m.put("type", f.type().name());
            m.put("amount", usd(f.amount()));
            m.put("qty", f.qty());
            m.put("price", px(f.price()));
            m.put("strike", px(f.strike()));
            m.put("notional", usd(f.notional()));
            m.put("ratePct", f.rate() / (double) Fixed.RATE_SCALE * 100);
            m.put("days", f.days());
            flows.add(m);
        }
        List<Map<String, Object>> events = new ArrayList<>();
        for (Event e : engine.journalEvents(e -> e.contractId == id && (e.type == EventType.BOOK_TRADE
                || e.type == EventType.RESET || e.type == EventType.UNWIND)
                || (e.type == EventType.DIVIDEND && e.instrumentId == c.instrumentId), 500)) {
            events.add(Map.of("seq", e.seq, "date", iso(e.date), "type", EventType.name(e.type), "qty", e.qty,
                    "price", px(e.price), "value", px(e.value)));
        }
        List<Map<String, Object>> prices = new ArrayList<>();
        engine.closes(c.instrumentId).forEach((d, p) -> prices.add(Map.of("date", iso(d), "close", px(p))));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("position", row(c, bookedQty(id)));
        out.put("cashflows", flows);
        out.put("events", events);
        out.put("prices", prices);
        return out;
    }

    // ------------------------------------------------------------------------------------------- commands

    public record BookRequest(String ticker, String side, long quantity, String product, Double spreadBps,
                              Long accountId, Double price) {
    }

    @PostMapping("/trades")
    public Map<String, Object> book(@RequestBody BookRequest r) {
        Instrument inst = instruments.byTicker(r.ticker())
                .orElseThrow(() -> new IllegalArgumentException("unknown ticker " + r.ticker()));
        if (r.quantity() <= 0) {
            throw new IllegalArgumentException("quantity must be positive");
        }
        boolean buy = r.side() == null || r.side().equalsIgnoreCase("BUY") || r.side().equalsIgnoreCase("LONG");
        Long last = engine.lastClose(inst.id());
        long price = r.price() != null ? Fixed.price(r.price()) : (last != null ? last : Fixed.price(inst.initialPrice()));
        long id = engine.allocateContractId();
        long seq = engine.submit(Event.bookTrade(id, r.accountId() == null ? 101 : r.accountId(), inst.id(),
                ProductType.parse(r.product() == null ? "EQUITY_SWAP" : r.product()),
                buy ? r.quantity() : -r.quantity(), price, Fixed.bps(r.spreadBps() == null ? 50 : r.spreadBps()),
                engine.currentDate()));
        return Map.of("contractId", id, "seq", seq, "position", row(engine.contract(id), buy ? 1 : -1));
    }

    public record UnwindRequest(long quantity, Double price) {
    }

    @PostMapping("/contracts/{id}/unwind")
    public Map<String, Object> unwind(@PathVariable long id, @RequestBody UnwindRequest r) {
        ContractState c = engine.contract(id);
        if (c == null) {
            throw new IllegalArgumentException("no such contract " + id);
        }
        long price = r.price() != null ? Fixed.price(r.price()) : engine.lastClose(c.instrumentId);
        long seq = engine.submit(Event.unwind(id, r.quantity(), price, engine.currentDate()));
        return Map.of("seq", seq, "position", row(engine.contract(id), bookedQty(id)),
                "rejections", engine.projection().rejections().stream().filter(x -> x.seq() == seq).toList());
    }

    /** Simulates the next business day: rate fix, closes (random walk), month-start resets and the EOD accrual. */
    @PostMapping("/eod")
    public Map<String, Object> endOfDay() {
        int today = engine.currentDate();
        LocalDate next = LocalDate.ofEpochDay(today).plusDays(1);
        while (next.getDayOfWeek() == DayOfWeek.SATURDAY || next.getDayOfWeek() == DayOfWeek.SUNDAY) {
            next = next.plusDays(1);
        }
        int date = (int) next.toEpochDay();
        long t0 = System.nanoTime();
        long first = engine.submit(Event.rateFix(engine.rateFixes().lastEntry().getValue()
                + (long) (eodRandom.nextGaussian() * Fixed.bps(1.5)), date));
        for (Instrument i : instruments.all()) {
            long p = engine.lastClose(i.id());
            engine.submit(Event.marketClose(i.id(), Math.max(Fixed.price(1),
                    Math.round(p * (1 + eodRandom.nextGaussian() * 0.015))), date));
        }
        if (next.getMonthValue() != LocalDate.ofEpochDay(today).getMonthValue()) {
            for (ContractState c : engine.contracts()) {
                if (c.isOpen() && c.isSwap()) {
                    engine.submit(Event.reset(c.contractId, engine.lastClose(c.instrumentId), date));
                }
            }
        }
        long last = engine.submit(Event.accrue(date, date - today));
        engine.read(e -> null);
        return Map.of("businessDate", next.toString(), "events", last - first + 1,
                "millis", (System.nanoTime() - t0) / 1e6);
    }

    // ------------------------------------------------------------------------------------------- performance

    @GetMapping("/metrics")
    public Map<String, Object> metrics() {
        EngineService.EngineStats s = engine.stats();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("engine", s);
        var rt = Runtime.getRuntime();
        m.put("jvm", Map.of("java", System.getProperty("java.version"), "cpus", rt.availableProcessors(),
                "heapUsedMb", (rt.totalMemory() - rt.freeMemory()) >> 20, "heapMaxMb", rt.maxMemory() >> 20,
                "gc", ManagementFactory.getGarbageCollectorMXBeans().stream()
                        .map(g -> Map.of("name", g.getName(), "count", g.getCollectionCount(),
                                "millis", g.getCollectionTime())).toList()));
        return m;
    }

    /** Benchmark results produced by scripts/bench.sh (bundled at build time, or read from the working dir). */
    @GetMapping(value = "/bench", produces = "application/json")
    public String bench() throws IOException {
        Path local = Path.of("bench-results/results.json");
        if (Files.exists(local)) {
            return Files.readString(local);
        }
        Path parent = Path.of("../bench-results/results.json");
        if (Files.exists(parent)) {
            return Files.readString(parent);
        }
        try (InputStream in = getClass().getResourceAsStream("/bench/results.json")) {
            return in == null ? "{}" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @PostMapping("/replay")
    public EngineService.ReplayResult replay(@RequestParam(defaultValue = "8") int partitions) {
        if (partitions < 1 || partitions > 32) {
            throw new IllegalArgumentException("partitions must be 1..32");
        }
        return engine.replay(partitions);
    }

    /** Quick in-process throughput run on a separate engine (the live book is untouched). */
    @PostMapping("/loadtest")
    public List<Map<String, Object>> loadTest(@RequestParam(defaultValue = "50000") int contracts,
                                              @RequestParam(defaultValue = "20") int days) {
        if (contracts > 200_000 || days > 120) {
            throw new IllegalArgumentException("max 200k contracts, 120 days");
        }
        List<Map<String, Object>> out = new ArrayList<>();
        WorkloadGenerator.Params p = WorkloadGenerator.Params.defaults().withSize(1_000, contracts, days);
        for (int parts : new int[]{1, 2, 4, 8}) {
            try (Engine e = new Engine(EngineConfig.builder().partitions(parts).expectedContracts(contracts * 2)
                    .build()).start()) {
                WorkloadGenerator gen = new WorkloadGenerator(p);
                Event ev = new Event();
                long t0 = System.nanoTime();
                while (gen.next(ev)) {
                    e.submit(ev);
                }
                e.awaitQuiescent();
                double secs = (System.nanoTime() - t0) / 1e9;
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("partitions", parts);
                m.put("events", e.submittedCount());
                m.put("contractUpdates", e.contractUpdates());
                m.put("eventsPerSec", e.submittedCount() / secs);
                m.put("updatesPerSec", e.contractUpdates() / secs);
                m.put("p99Micros", e.latency().p99() / 1000.0);
                m.put("digest", Long.toHexString(e.digest()));
                out.add(m);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------- recon + agent

    @GetMapping("/breaks")
    public List<Break> breaks() {
        return recon.breaks();
    }

    @PostMapping("/agent/investigate/{breakId}")
    public Map<String, Object> investigate(@PathVariable String breakId,
                                           @RequestParam(required = false) String planner,
                                           @RequestParam(required = false) String variant) {
        if (recon.get(breakId) == null) {
            throw new IllegalArgumentException("no such break " + breakId);
        }
        return agent.investigate(breakId, planner, variant).view();
    }

    public record ChatRequest(String message, String planner) {
    }

    @PostMapping("/agent/chat")
    public Map<String, Object> chat(@RequestBody ChatRequest r) {
        if (r.message() == null || r.message().isBlank() || r.message().length() > 4_000) {
            throw new IllegalArgumentException("message must be 1..4000 characters");
        }
        return agent.chat(r.message(), r.planner()).view();
    }

    @GetMapping("/agent/status")
    public Map<String, Object> agentStatus() {
        return agent.status();
    }

    @PostMapping("/agent/eval")
    public AgentService.EvalReport eval(@RequestParam(defaultValue = "mock") String planner,
                                        @RequestParam(defaultValue = "investigator-v2") String variant) {
        return agent.evaluate(planner, variant);
    }

    @GetMapping("/instruments")
    public List<Map<String, Object>> instrumentList() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Instrument i : instruments.all()) {
            Long last = engine.lastClose(i.id());
            out.add(Map.of("ticker", i.ticker(), "name", i.name(), "sector", i.sector(),
                    "lastClose", last == null ? i.initialPrice() : px(last)));
        }
        return out;
    }

    @ExceptionHandler({IllegalArgumentException.class})
    public ResponseEntity<Map<String, String>> badRequest(RuntimeException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error",
                String.valueOf(ex.getMessage()).toLowerCase(Locale.ROOT).startsWith("no such")
                        ? ex.getMessage() : "bad request: " + ex.getMessage()));
    }
}
