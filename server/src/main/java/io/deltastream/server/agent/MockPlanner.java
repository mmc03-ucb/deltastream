package io.deltastream.server.agent;

import io.deltastream.server.recon.RootCause;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Offline planner: a hand-written investigation playbook that calls the same tools the model would, in a fixed order,
 * and tests the same hypotheses numerically. It needs no API key, so tests and CI exercise the full tool surface, and
 * it gives the LLM planner a deterministic baseline to be evaluated against.
 */
public final class MockPlanner implements Planner {
    private static final double TOL = 0.05;
    private final AgentTools tools;

    public MockPlanner(AgentTools tools) {
        this.tools = tools;
    }

    @Override
    public String name() {
        return "mock-playbook";
    }

    private Object call(AgentTools session, AgentTrace trace, String tool, Map<String, Object> input) {
        long t0 = System.nanoTime();
        Object out = session.execute(tool, input);
        trace.steps.add(new AgentTrace.Step("tool_call", tool, input, out, null, (System.nanoTime() - t0) / 1_000_000));
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o) {
        return (Map<String, Object>) o;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Object o) {
        return (List<Map<String, Object>>) o;
    }

    private static double d(Map<String, Object> m, String k) {
        return ((Number) m.get(k)).doubleValue();
    }

    @Override
    public AgentTrace investigate(String breakId, String promptVariant) {
        long t0 = System.currentTimeMillis();
        AgentTools s = tools.session(name());
        AgentTrace trace = new AgentTrace(name(), "none (offline)");
        Map<String, Object> b = map(call(s, trace, "get_break", Map.of("break_id", breakId)));
        if (b.containsKey("error")) {
            trace.answer = "Unknown break " + breakId;
            return trace;
        }
        long contractId = ((Number) b.get("contract_id")).longValue();
        Map<String, Object> contract = map(call(s, trace, "get_contract", Map.of("contract_id", contractId)));
        double ours = d(b, "ours_usd");
        double theirs = d(b, "counterparty_usd");
        String type = (String) b.get("cashflow_type");
        String date = (String) b.get("value_date");
        RootCause cause = RootCause.UNKNOWN;
        String why = "No tested hypothesis reproduced the counterparty amount.";
        String action = "Escalate to the middle-office break desk with both statements.";

        if (theirs == 0 && ours != 0) {
            cause = RootCause.MISSING_CASHFLOW;
            why = String.format(Locale.ROOT, "We settled %.2f USD (%s on %s) but the counterparty statement has no "
                    + "matching line.", ours, type, date);
            action = "Send the counterparty the event details (journal seq) and ask them to book the missing "
                    + "cash flow.";
        } else if (ours == 0 && theirs != 0) {
            cause = RootCause.MISSING_CASHFLOW;
            why = String.format(Locale.ROOT, "The counterparty reports %.2f USD for %s on %s with no matching "
                    + "event on our side.", theirs, type, date);
            action = "Check for an unbooked lifecycle event; book it or reject the counterparty line.";
        } else if (type.equals("DIVIDEND")) {
            call(s, trace, "load_skill", Map.of("name", "dividend-breaks"));
            List<Map<String, Object>> divs = list(call(s, trace, "get_cashflows",
                    Map.of("contract_id", contractId, "types", List.of("DIVIDEND"))));
            for (Map<String, Object> f : divs) {
                if (f.get("date").equals(date)) {
                    double gross = Math.round(d(f, "qty") * d(f, "price") * 100) / 100.0;
                    if (Math.abs(gross - theirs) <= TOL) {
                        cause = RootCause.DIVIDEND_PASS_THROUGH;
                        why = String.format(Locale.ROOT, "Gross dividend is %.0f shares x %.4f = %.2f USD. We paid "
                                + "%.2f (%.0f%% pass-through for a long swap); the counterparty paid the full gross "
                                + "%.2f.", d(f, "qty"), d(f, "price"), gross, ours, ours / gross * 100, theirs);
                        action = "Confirm the agreed withholding rate in the confirmation; if 85% is contractual, "
                                + "ask the counterparty to re-issue at net.";
                    }
                }
            }
        } else if (type.equals("RESET_FINANCING")) {
            call(s, trace, "load_skill", Map.of("name", "financing-breaks"));
            Map<String, Object> r365 = map(call(s, trace, "recompute_financing",
                    Map.of("contract_id", contractId, "reset_date", date, "day_count_basis", 365)));
            if (!r365.containsKey("error") && Math.abs(d(r365, "recomputed_financing_usd") - theirs) <= TOL) {
                cause = RootCause.DAY_COUNT_CONVENTION;
                why = String.format(Locale.ROOT, "Re-pricing the period's %s accruals on ACT/365 gives %.2f USD, "
                        + "matching the counterparty's %.2f; ours (%.2f) is ACT/360 per the contract.",
                        r365.get("period_accruals"), d(r365, "recomputed_financing_usd"), theirs, ours);
                action = "Counterparty should re-price financing on ACT/360 per the confirmation.";
            } else if (!r365.containsKey("error")) {
                double spread = d(contract, "spread_bps");
                Map<String, Object> plus1 = map(call(s, trace, "recompute_financing", Map.of("contract_id", contractId,
                        "reset_date", date, "day_count_basis", 360, "spread_bps", spread + 1)));
                double perBp = d(plus1, "recomputed_financing_usd") - ours;
                if (Math.abs(perBp) > 1e-9) {
                    double implied = Math.round((theirs - ours) / perBp);
                    Map<String, Object> check = map(call(s, trace, "recompute_financing", Map.of(
                            "contract_id", contractId, "reset_date", date, "day_count_basis", 360,
                            "spread_bps", spread + implied)));
                    if (implied != 0 && Math.abs(d(check, "recomputed_financing_usd") - theirs) <= TOL) {
                        cause = RootCause.FINANCING_SPREAD;
                        why = String.format(Locale.ROOT, "Each 1bp of spread moves this period's financing by %.2f "
                                + "USD. Re-pricing at %.0fbp instead of the booked %.0fbp gives %.2f, matching the "
                                + "counterparty (%.2f).", Math.abs(perBp), spread + implied, spread,
                                d(check, "recomputed_financing_usd"), theirs);
                        action = "Check the spread on the counterparty's confirmation; amend whichever side "
                                + "deviates from the executed terms.";
                    }
                }
            }
        } else if (type.equals("RESET_PERFORMANCE") || type.equals("UNWIND_PERFORMANCE")) {
            call(s, trace, "load_skill", Map.of("name", "performance-breaks"));
            List<Map<String, Object>> flows = list(call(s, trace, "get_cashflows",
                    Map.of("contract_id", contractId, "types", List.of(type))));
            for (Map<String, Object> f : flows) {
                if (!f.get("date").equals(date)) {
                    continue;
                }
                double qty = d(f, "qty");
                double price = d(f, "price");
                double strike = d(f, "strike_before");
                if (type.equals("RESET_PERFORMANCE")) {
                    double impliedPrice = strike + theirs / qty;
                    String from = LocalDate.parse(date).minusDays(7).toString();
                    List<Map<String, Object>> closes = list(call(s, trace, "get_market_data",
                            Map.of("ticker", b.get("ticker"), "from_date", from, "to_date", date)));
                    for (Map<String, Object> c : closes) {
                        if (!c.get("date").equals(date) && Math.abs(d(c, "close") - impliedPrice) < 0.0005) {
                            cause = RootCause.RESET_PRICE;
                            why = String.format(Locale.ROOT, "The counterparty amount implies a reset price of %.4f "
                                    + "(= strike %.4f + %.2f / %.0f), which is the %s close, not the %s close of "
                                    + "%.4f we reset at.", impliedPrice, strike, theirs, qty, c.get("date"), date,
                                    price);
                            action = "Counterparty used a stale fixing; ask them to re-run the reset with the "
                                    + date + " close.";
                        }
                    }
                } else {
                    double sign = Math.signum(ours) * Math.signum(price - strike);
                    double impliedQty = theirs / (sign * (price - strike));
                    if (Math.abs(impliedQty - Math.rint(impliedQty)) < 0.01 && Math.abs(impliedQty - qty) >= 1) {
                        cause = RootCause.UNWIND_QUANTITY;
                        why = String.format(Locale.ROOT, "Unwind P&L per share is %.4f; the counterparty amount "
                                + "implies %.0f shares unwound versus %.0f in our journal.", price - strike,
                                impliedQty, qty);
                        action = "Compare the unwind confirmation quantity; correct the side that deviates from the "
                                + "executed unwind.";
                    }
                }
            }
        }
        double confidence = cause == RootCause.UNKNOWN ? 0.2 : 0.95;
        Map<String, Object> submit = new LinkedHashMap<>();
        submit.put("break_id", breakId);
        submit.put("root_cause", cause.name());
        submit.put("explanation", why);
        submit.put("recommended_action", action);
        submit.put("confidence", confidence);
        call(s, trace, "submit_finding", submit);
        trace.finding = s.submittedFinding();
        trace.answer = why;
        trace.stopReason = "finding_submitted";
        trace.millis = System.currentTimeMillis() - t0;
        return trace;
    }

    private static final Pattern TRADE = Pattern.compile(
            "(?i)\\b(buy|sell|long|short)\\s+([\\d,\\.]+)\\s*(k|m)?\\s*(?:shares\\s+of\\s+|of\\s+)?([a-z]{3,5})\\b");
    private static final Pattern SPREAD = Pattern.compile("(?i)([\\d\\.]+)\\s*(?:bp|bps)");
    private static final Pattern ACCOUNT = Pattern.compile("(?i)account\\s*#?\\s*(\\d+)");
    private static final Pattern PRICE = Pattern.compile("(?i)(?:at|@)\\s*\\$?(\\d+(?:\\.\\d+)?)(?![\\d.]|\\s*bps?\\b)");

    @Override
    public AgentTrace chat(String message) {
        long t0 = System.currentTimeMillis();
        AgentTools s = tools.session(name());
        AgentTrace trace = new AgentTrace(name(), "none (offline)");
        Matcher m = TRADE.matcher(message);
        if (m.find()) {
            double n = Double.parseDouble(m.group(2).replace(",", ""));
            if (m.group(3) != null) {
                n *= m.group(3).equalsIgnoreCase("k") ? 1_000 : 1_000_000;
            }
            Map<String, Object> in = new LinkedHashMap<>();
            in.put("ticker", m.group(4).toUpperCase(Locale.ROOT));
            in.put("side", m.group(1).equalsIgnoreCase("buy") || m.group(1).equalsIgnoreCase("long") ? "BUY" : "SELL");
            in.put("quantity", (long) n);
            in.put("product", message.toLowerCase(Locale.ROOT).contains("cfd") ? "CFD" : "EQUITY_SWAP");
            Matcher sp = SPREAD.matcher(message);
            in.put("spread_bps", sp.find() ? Double.parseDouble(sp.group(1)) : 50.0);
            Matcher ac = ACCOUNT.matcher(message);
            in.put("account_id", ac.find() ? Long.parseLong(ac.group(1)) : 101L);
            Matcher pr = PRICE.matcher(message);
            if (pr.find()) {
                in.put("price", Double.parseDouble(pr.group(1)));
            }
            Object out = call(s, trace, "preview_trade", in);
            trace.ticket = s.tradeTicket();
            trace.answer = trace.ticket != null
                    ? "Here is the ticket I prepared. Nothing is booked until you confirm it."
                    : "I couldn't prepare that ticket: " + out;
        } else if (message.toLowerCase(Locale.ROOT).contains("break")) {
            List<Map<String, Object>> breaks = list(call(s, trace, "list_breaks", Map.of()));
            List<String> lines = new ArrayList<>();
            for (Map<String, Object> b : breaks) {
                lines.add(String.format(Locale.ROOT, "%s %s %s %s diff %.2f USD (%s)", b.get("break_id"),
                        b.get("ticker"), b.get("cashflow_type"), b.get("value_date"), d(b, "difference_usd"),
                        b.get("status")));
            }
            trace.answer = breaks.size() + " breaks:\n" + String.join("\n", lines);
        } else {
            trace.answer = "Offline mode understands trade requests (e.g. \"buy 5,000 NOVA swap at 50bp for account "
                    + "102\") and \"show breaks\". Set ANTHROPIC_API_KEY to use Claude for free-form questions.";
        }
        trace.stopReason = "end_turn";
        trace.millis = System.currentTimeMillis() - t0;
        return trace;
    }
}
