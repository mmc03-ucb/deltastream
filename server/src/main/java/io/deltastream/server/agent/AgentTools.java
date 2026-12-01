package io.deltastream.server.agent;

import io.deltastream.engine.core.ContractState;
import io.deltastream.engine.model.Event;
import io.deltastream.engine.model.EventType;
import io.deltastream.engine.model.ProductType;
import io.deltastream.engine.util.Fixed;
import io.deltastream.server.domain.CashFlow;
import io.deltastream.server.domain.CashFlowType;
import io.deltastream.server.domain.EngineService;
import io.deltastream.server.domain.Instrument;
import io.deltastream.server.domain.InstrumentRegistry;
import io.deltastream.server.recon.Break;
import io.deltastream.server.recon.Finding;
import io.deltastream.server.recon.ReconService;
import io.deltastream.server.recon.RootCause;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The agent's tool surface, independent of any LLM SDK: JSON-schema definitions plus an executor. The Claude planner
 * and the offline mock planner call exactly the same tools, so traces and evaluations are comparable. Tools are
 * read-only except {@code submit_finding} (records a finding on a break) and {@code preview_trade} (validates a ticket
 * but never books it: a human confirms in the UI).
 */
public final class AgentTools {

    /** One tool definition: name, description, JSON schema properties and required fields. */
    public record ToolDef(String name, String description, Map<String, Object> properties, List<String> required,
                          boolean strict) {
    }

    public static final Set<String> SKILLS = Set.of("dividend-breaks", "financing-breaks", "performance-breaks",
            "trade-booking");

    private final EngineService engine;
    private final ReconService recon;
    private final InstrumentRegistry instruments;

    public AgentTools(EngineService engine, ReconService recon, InstrumentRegistry instruments) {
        this.engine = engine;
        this.recon = recon;
        this.instruments = instruments;
    }

    // ------------------------------------------------------------------------------------------ definitions

    private static Map<String, Object> str(String description) {
        return Map.of("type", "string", "description", description);
    }

    private static Map<String, Object> integer(String description) {
        return Map.of("type", "integer", "description", description);
    }

    private static Map<String, Object> number(String description) {
        return Map.of("type", "number", "description", description);
    }

    private static Map<String, Object> enumOf(String description, List<String> values) {
        return Map.of("type", "string", "description", description, "enum", values);
    }

    private static Map<String, Object> props(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    public List<ToolDef> definitions() {
        List<String> causes = Arrays.stream(RootCause.values()).map(Enum::name).toList();
        return List.of(
                new ToolDef("list_breaks", "List open and investigated reconciliation breaks between our settled "
                        + "cash flows and the counterparty statement.", props(), List.of(), false),
                new ToolDef("get_break", "Get one break: contract, value date, cash-flow type, our amount, the "
                        + "counterparty's amount and the difference (ours - theirs), in USD.",
                        props("break_id", str("Break id, e.g. BRK-003")), List.of("break_id"), false),
                new ToolDef("get_contract", "Get a contract's terms (product, side, open quantity, entry price, "
                        + "current strike, financing spread, trade date) and its current P&L state.",
                        props("contract_id", integer("Contract id")), List.of("contract_id"), false),
                new ToolDef("get_cashflows", "Get our derived cash flows for a contract (from the event-sourced "
                        + "projection). Each row has seq, date, type, amount, qty, price, strike (the strike before the "
                        + "event), notional, effective annual rate and accrual days. Filter by types to keep it short.",
                        props("contract_id", integer("Contract id"),
                                "types", Map.of("type", "array", "description", "Optional cash-flow types to include",
                                        "items", enumOf("Cash-flow type",
                                                Arrays.stream(CashFlowType.values()).map(Enum::name).toList()))),
                        List.of("contract_id"), false),
                new ToolDef("get_lifecycle_events", "Read the sequenced input events from the journal (the source "
                        + "of truth) that touched a contract: its booking, resets, unwinds and dividends on its "
                        + "underlying.", props("contract_id", integer("Contract id")), List.of("contract_id"), false),
                new ToolDef("get_market_data", "Daily closing prices for an underlying between two dates "
                        + "(inclusive, ISO yyyy-mm-dd).", props("ticker", str("Ticker, e.g. NOVA"),
                        "from_date", str("Start date yyyy-mm-dd"), "to_date", str("End date yyyy-mm-dd")),
                        List.of("ticker", "from_date", "to_date"), false),
                new ToolDef("get_rate_fixes", "Daily benchmark (overnight) rate fixings between two dates, in %.",
                        props("from_date", str("Start date yyyy-mm-dd"), "to_date", str("End date yyyy-mm-dd")),
                        List.of("from_date", "to_date"), false),
                new ToolDef("recompute_financing", "What-if calculator: re-price the financing settled at a swap "
                        + "reset from the daily accruals of that period, with an alternative day-count basis and/or "
                        + "spread. Use it to test hypotheses about financing breaks.",
                        props("contract_id", integer("Contract id"),
                                "reset_date", str("Value date of the reset whose financing to recompute, yyyy-mm-dd"),
                                "day_count_basis", integer("Day-count denominator: 360 (ACT/360, ours) or 365"),
                                "spread_bps", number("Optional spread override in basis points; default is the "
                                        + "contract's spread")),
                        List.of("contract_id", "reset_date", "day_count_basis"), false),
                new ToolDef("load_skill", "Load an investigation playbook (skill) with domain rules and the steps "
                        + "to follow. Available: " + String.join(", ", SKILLS.stream().sorted().toList()) + ".",
                        props("name", enumOf("Skill name", SKILLS.stream().sorted().toList())), List.of("name"),
                        false),
                new ToolDef("submit_finding", "Record the conclusion of a break investigation. Call exactly once, "
                        + "after you have verified the hypothesis numerically.",
                        props("break_id", str("Break id"),
                                "root_cause", enumOf("Root-cause category", causes),
                                "explanation", str("Two or three sentences with the numbers that prove the cause"),
                                "recommended_action", str("Concrete next step for operations"),
                                "confidence", number("0 to 1")),
                        List.of("break_id", "root_cause", "explanation", "recommended_action", "confidence"), true),
                new ToolDef("list_instruments", "List tradable underlyings with ticker, name and last close.",
                        props(), List.of(), false),
                new ToolDef("preview_trade", "Validate and price a new swap or CFD booking from the user's request "
                        + "and return a ticket for a human to confirm. Does NOT book anything.",
                        props("ticker", str("Underlying ticker"),
                                "side", enumOf("Client side", List.of("BUY", "SELL")),
                                "quantity", integer("Number of shares (positive)"),
                                "product", enumOf("Product", List.of("EQUITY_SWAP", "CFD")),
                                "spread_bps", number("Financing spread in bp over the benchmark"),
                                "account_id", integer("Client account id"),
                                "price", number("Optional execution price; defaults to the last close")),
                        List.of("ticker", "side", "quantity", "product", "spread_bps", "account_id"), false));
    }

    // ------------------------------------------------------------------------------------------- execution

    /** A finding submitted during this tool session, if any. */
    private Finding submitted;
    private Map<String, Object> ticket;
    private String investigator = "agent";

    public AgentTools session(String investigatorName) {
        AgentTools t = new AgentTools(engine, recon, instruments);
        t.investigator = investigatorName;
        return t;
    }

    public Finding submittedFinding() {
        return submitted;
    }

    public Map<String, Object> tradeTicket() {
        return ticket;
    }

    /** Executes a tool. Errors are returned as {@code {"error": ...}} so the model can recover. */
    public Object execute(String name, Map<String, Object> in) {
        try {
            return switch (name) {
                case "list_breaks" -> recon.breaks().stream().map(this::breakView).toList();
                case "get_break" -> {
                    Break b = recon.get(text(in, "break_id"));
                    yield b == null ? error("no such break") : breakView(b);
                }
                case "get_contract" -> contractView(lng(in, "contract_id"));
                case "get_cashflows" -> cashflows(lng(in, "contract_id"), in.get("types"));
                case "get_lifecycle_events" -> lifecycleEvents(lng(in, "contract_id"));
                case "get_market_data" -> marketData(text(in, "ticker"), date(in, "from_date"), date(in, "to_date"));
                case "get_rate_fixes" -> rateFixes(date(in, "from_date"), date(in, "to_date"));
                case "recompute_financing" -> recomputeFinancing(lng(in, "contract_id"), date(in, "reset_date"),
                        (int) lng(in, "day_count_basis"), in.get("spread_bps") == null ? null
                                : ((Number) in.get("spread_bps")).doubleValue());
                case "load_skill" -> skill(text(in, "name"));
                case "submit_finding" -> submitFinding(in);
                case "list_instruments" -> instrumentList();
                case "preview_trade" -> previewTrade(in);
                default -> error("unknown tool " + name);
            };
        } catch (RuntimeException ex) {
            return error(ex.getClass().getSimpleName() + ": " + ex.getMessage());
        }
    }

    private static Map<String, Object> error(String msg) {
        return Map.of("error", msg);
    }

    private static String text(Map<String, Object> in, String k) {
        Object v = in.get(k);
        if (v == null) {
            throw new IllegalArgumentException("missing " + k);
        }
        return v.toString();
    }

    private static long lng(Map<String, Object> in, String k) {
        Object v = in.get(k);
        if (v instanceof Number n) {
            return n.longValue();
        }
        if (v == null) {
            throw new IllegalArgumentException("missing " + k);
        }
        return Long.parseLong(v.toString().replaceAll("[^0-9-]", ""));
    }

    private static int date(Map<String, Object> in, String k) {
        return (int) LocalDate.parse(text(in, k)).toEpochDay();
    }

    private static String iso(int epochDay) {
        return LocalDate.ofEpochDay(epochDay).toString();
    }

    static double usd(long micros) {
        return Math.round(micros / 10_000.0) / 100.0;
    }

    private static double px(long price) {
        return price / (double) Fixed.PRICE_SCALE;
    }

    private static double pct(long rate) {
        return Math.round(rate / (double) Fixed.RATE_SCALE * 100 * 1e6) / 1e6;
    }

    private Map<String, Object> breakView(Break b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("break_id", b.id());
        m.put("contract_id", b.contractId());
        m.put("ticker", b.ticker());
        m.put("product", b.product());
        m.put("side", b.side());
        m.put("value_date", b.date());
        m.put("cashflow_type", b.type());
        m.put("ours_usd", b.ours());
        m.put("counterparty_usd", b.theirs());
        m.put("difference_usd", b.difference());
        m.put("status", b.status());
        return m;
    }

    private Map<String, Object> contractView(long id) {
        ContractState c = engine.contract(id);
        if (c == null) {
            return error("no such contract");
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("contract_id", c.contractId);
        m.put("account_id", c.accountId);
        m.put("ticker", instruments.ticker(c.instrumentId));
        m.put("product", ProductType.name(c.product));
        m.put("status", c.isOpen() ? "OPEN" : "CLOSED");
        m.put("open_qty", c.qty);
        m.put("entry_price", px(c.entryPrice));
        m.put("current_strike", px(c.resetPrice));
        m.put("last_price", px(c.lastPrice));
        m.put("spread_bps", Math.round(c.spread / (double) Fixed.bps(1) * 100) / 100.0);
        m.put("trade_date", iso(c.tradeDate));
        m.put("last_reset_date", iso(c.lastResetDate));
        m.put("resets", c.resets);
        m.put("realized_pnl_usd", usd(c.realizedPnl));
        m.put("unrealized_pnl_usd", usd(c.unrealizedPnl()));
        m.put("dividends_usd", usd(c.dividends));
        m.put("financing_settled_usd", usd(c.settledFinancing));
        m.put("financing_accrued_usd", usd(c.accruedFinancing));
        m.put("rules", Map.of("day_count", "ACT/360",
                "dividend_pass_through_long", c.isSwap() ? "85% (net of 15% withholding)" : "100%",
                "dividend_short", "pays 100% of gross",
                "financing_long", "pays benchmark + spread", "financing_short", "receives benchmark - spread",
                "resets", c.isSwap() ? "monthly: performance and accrued financing settle, strike moves to reset price"
                        : "none (CFD financing is charged daily)"));
        return m;
    }

    private List<Map<String, Object>> cashflows(long contractId, Object types) {
        Set<String> filter = types instanceof List<?> l && !l.isEmpty()
                ? Set.copyOf(l.stream().map(Object::toString).toList()) : null;
        List<Map<String, Object>> out = new ArrayList<>();
        for (CashFlow f : engine.projection().flows(contractId)) {
            if (filter != null && !filter.contains(f.type().name())) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("seq", f.seq());
            m.put("date", iso(f.date()));
            m.put("type", f.type().name());
            m.put("amount_usd", usd(f.amount()));
            m.put("qty", f.qty());
            m.put("price", px(f.price()));
            m.put("strike_before", px(f.strike()));
            m.put("notional_usd", usd(f.notional()));
            if (f.rate() != 0 && f.type() != CashFlowType.BOOKED) {
                m.put("effective_rate_pct", pct(f.rate()));
            }
            if (f.days() != 0) {
                m.put("accrual_days", f.days());
            }
            out.add(m);
        }
        return out.size() > 120 ? out.subList(out.size() - 120, out.size()) : out;
    }

    private List<Map<String, Object>> lifecycleEvents(long contractId) {
        ContractState c = engine.contract(contractId);
        if (c == null) {
            return List.of(error("no such contract"));
        }
        List<Event> evs = engine.journalEvents(e -> e.contractId == contractId
                && (e.type == EventType.BOOK_TRADE || e.type == EventType.RESET || e.type == EventType.UNWIND)
                || (e.type == EventType.DIVIDEND && e.instrumentId == c.instrumentId), 200);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Event e : evs) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("seq", e.seq);
            m.put("date", iso(e.date));
            m.put("type", EventType.name(e.type));
            if (e.type == EventType.BOOK_TRADE) {
                m.put("qty", e.qty);
                m.put("price", px(e.price));
                m.put("spread_bps", e.value / (double) Fixed.bps(1));
            } else if (e.type == EventType.DIVIDEND) {
                m.put("gross_per_share", px(e.value));
            } else {
                if (e.type == EventType.UNWIND) {
                    m.put("qty", e.qty);
                }
                m.put("price", px(e.price));
            }
            out.add(m);
        }
        return out;
    }

    private Object marketData(String ticker, int from, int to) {
        var inst = instruments.byTicker(ticker);
        if (inst.isEmpty()) {
            return error("unknown ticker");
        }
        List<Map<String, Object>> out = new ArrayList<>();
        engine.closes(inst.get().id()).subMap(from, true, to, true).forEach((d, p) ->
                out.add(Map.of("date", iso(d), "close", px(p))));
        return out.size() > 40 ? out.subList(out.size() - 40, out.size()) : out;
    }

    private Object rateFixes(int from, int to) {
        List<Map<String, Object>> out = new ArrayList<>();
        engine.rateFixes().subMap(from, true, to, true).forEach((d, r) ->
                out.add(Map.of("date", iso(d), "rate_pct", pct(r))));
        return out.size() > 40 ? out.subList(out.size() - 40, out.size()) : out;
    }

    /** Re-prices the accruals settled at {@code resetDate} with an alternative basis and/or spread. */
    Object recomputeFinancing(long contractId, int resetDate, int basis, Double spreadBps) {
        ContractState c = engine.contract(contractId);
        if (c == null) {
            return error("no such contract");
        }
        if (basis != 360 && basis != 365) {
            return error("day_count_basis must be 360 or 365");
        }
        List<CashFlow> flows = engine.projection().flows(contractId);
        CashFlow reset = flows.stream().filter(f -> f.type() == CashFlowType.RESET_FINANCING && f.date() == resetDate)
                .findFirst().orElse(null);
        if (reset == null) {
            return error("no reset financing settlement on " + iso(resetDate) + " for this contract");
        }
        long periodStart = flows.stream().filter(f -> f.type() == CashFlowType.RESET_FINANCING
                && f.seq() < reset.seq()).mapToLong(CashFlow::seq).max().orElse(0);
        boolean partialUnwind = flows.stream().anyMatch(f -> f.type() == CashFlowType.UNWIND_FINANCING
                && f.seq() > periodStart && f.seq() < reset.seq());
        double sign = c.qty >= 0 ? 1 : -1;
        double spread = c.spread / (double) Fixed.RATE_SCALE;
        double newSpread = spreadBps == null ? spread : spreadBps / 10_000.0;
        double total = 0;
        int accruals = 0;
        int days = 0;
        for (CashFlow f : flows) {
            if (f.type() == CashFlowType.FINANCING_ACCRUAL && f.seq() > periodStart && f.seq() < reset.seq()) {
                double effective = f.rate() / (double) Fixed.RATE_SCALE;
                double benchmark = effective - sign * spread;
                double rate = benchmark + sign * newSpread;
                total += -(f.notional() / (double) Fixed.MONEY_SCALE) * rate * f.days() / basis;
                accruals++;
                days += f.days();
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("contract_id", contractId);
        m.put("reset_date", iso(resetDate));
        m.put("period_accruals", accruals);
        m.put("period_days", days);
        m.put("day_count_basis", basis);
        m.put("spread_bps_used", Math.round(newSpread * 10_000 * 100) / 100.0);
        m.put("recomputed_financing_usd", Math.round(total * 100) / 100.0);
        m.put("our_settled_financing_usd", usd(reset.amount()));
        if (partialUnwind) {
            m.put("warning", "a partial unwind settled part of this period's accrual; recomputed figure is gross");
        }
        return m;
    }

    private Object skill(String name) {
        if (!SKILLS.contains(name)) {
            return error("unknown skill; available: " + SKILLS);
        }
        try (InputStream in = AgentTools.class.getResourceAsStream("/skills/" + name + ".md")) {
            return Map.of("skill", name, "content", new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException | NullPointerException ex) {
            return error("skill not found");
        }
    }

    private Object submitFinding(Map<String, Object> in) {
        String id = text(in, "break_id");
        if (recon.get(id) == null) {
            return error("no such break");
        }
        RootCause cause;
        try {
            cause = RootCause.valueOf(text(in, "root_cause").trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return error("root_cause must be one of " + Arrays.toString(RootCause.values()));
        }
        double confidence = in.get("confidence") instanceof Number n ? n.doubleValue() : 0.5;
        Finding f = new Finding(id, cause, text(in, "explanation"), text(in, "recommended_action"),
                Math.max(0, Math.min(1, confidence)), investigator);
        submitted = f;
        recon.record(f);
        return Map.of("recorded", true, "break_id", id, "root_cause", cause.name());
    }

    private Object instrumentList() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Instrument i : instruments.all()) {
            Long last = engine.lastClose(i.id());
            out.add(Map.of("ticker", i.ticker(), "name", i.name(), "sector", i.sector(),
                    "last_close", last == null ? i.initialPrice() : px(last)));
        }
        return out;
    }

    private Object previewTrade(Map<String, Object> in) {
        var inst = instruments.byTicker(text(in, "ticker"));
        if (inst.isEmpty()) {
            return error("unknown ticker; call list_instruments");
        }
        long qty = lng(in, "quantity");
        if (qty <= 0 || qty > 5_000_000) {
            return error("quantity must be between 1 and 5,000,000 shares");
        }
        String side = text(in, "side").toUpperCase(Locale.ROOT);
        if (!side.equals("BUY") && !side.equals("SELL")) {
            return error("side must be BUY or SELL");
        }
        byte product = ProductType.parse(text(in, "product"));
        double spreadBps = ((Number) in.getOrDefault("spread_bps", 50)).doubleValue();
        if (spreadBps < 0 || spreadBps > 1_000) {
            return error("spread_bps must be between 0 and 1000");
        }
        Long last = engine.lastClose(inst.get().id());
        double price = in.get("price") instanceof Number n ? n.doubleValue()
                : (last == null ? inst.get().initialPrice() : px(last));
        if (price <= 0) {
            return error("price must be positive");
        }
        long account = lng(in, "account_id");
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("ticker", inst.get().ticker());
        t.put("side", side);
        t.put("quantity", qty);
        t.put("product", ProductType.name(product));
        t.put("price", price);
        t.put("spread_bps", spreadBps);
        t.put("account_id", account);
        t.put("notional_usd", Math.round(qty * price * 100) / 100.0);
        double bench = pct(engine.rateFixes().isEmpty() ? 0 : engine.rateFixes().lastEntry().getValue());
        t.put("indicative_financing_rate_pct", side.equals("BUY") ? bench + spreadBps / 100 : bench - spreadBps / 100);
        t.put("status", "PENDING_CONFIRMATION");
        ticket = t;
        return t;
    }
}
