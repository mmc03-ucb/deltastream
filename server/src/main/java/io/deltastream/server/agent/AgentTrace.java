package io.deltastream.server.agent;

import io.deltastream.server.recon.Finding;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Everything an agent run did: each tool call with its input and output, the model's text, the finding and usage. */
public final class AgentTrace {
    public record Step(String kind, String tool, Object input, Object output, String text, long millis) {
    }

    public final String planner;
    public final String model;
    public final List<Step> steps = new ArrayList<>();
    public Finding finding;
    public Map<String, Object> ticket;
    public String answer;
    public String stopReason;
    public long inputTokens;
    public long outputTokens;
    public long cacheReadTokens;
    public long millis;

    public AgentTrace(String planner, String model) {
        this.planner = planner;
        this.model = model;
    }

    public int toolCalls() {
        return (int) steps.stream().filter(s -> s.kind().equals("tool_call")).count();
    }

    public Map<String, Object> view() {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("planner", planner);
        m.put("model", model);
        m.put("steps", steps);
        m.put("finding", finding);
        m.put("ticket", ticket);
        m.put("answer", answer);
        m.put("stopReason", stopReason);
        m.put("toolCalls", toolCalls());
        m.put("inputTokens", inputTokens);
        m.put("outputTokens", outputTokens);
        m.put("cacheReadTokens", cacheReadTokens);
        m.put("millis", millis);
        return m;
    }
}
