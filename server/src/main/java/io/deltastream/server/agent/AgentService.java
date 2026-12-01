package io.deltastream.server.agent;

import io.deltastream.server.recon.Break;
import io.deltastream.server.recon.ReconService;
import io.deltastream.server.recon.RootCause;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Chooses the planner (Claude when a key is configured, otherwise the offline playbook) and runs evaluations. */
public final class AgentService {
    private final MockPlanner mock;
    private final ClaudePlanner claude;
    private final ReconService recon;
    private final String mode;

    public AgentService(MockPlanner mock, ClaudePlanner claude, ReconService recon, String mode) {
        this.mock = mock;
        this.claude = claude;
        this.recon = recon;
        this.mode = mode;
    }

    public static boolean apiKeyConfigured() {
        String k = System.getenv("ANTHROPIC_API_KEY");
        return k != null && !k.isBlank();
    }

    public Planner planner(String override) {
        String m = override == null || override.isBlank() ? mode : override;
        return switch (m) {
            case "mock" -> mock;
            case "claude" -> claude;
            default -> apiKeyConfigured() ? claude : mock;
        };
    }

    public Map<String, Object> status() {
        return Map.of("mode", mode, "active", planner(null).name(), "apiKeyConfigured", apiKeyConfigured());
    }

    public AgentTrace investigate(String breakId, String planner, String promptVariant) {
        return planner(planner).investigate(breakId, promptVariant);
    }

    public AgentTrace chat(String message, String planner) {
        return planner(planner).chat(message);
    }

    public record EvalCase(String breakId, String type, RootCause expected, RootCause predicted, boolean correct,
                           int toolCalls, long inputTokens, long outputTokens, long millis) {
    }

    public record EvalReport(String planner, String promptVariant, int cases, int correct, double accuracy,
                             double meanToolCalls, long inputTokens, long outputTokens, double meanMillis,
                             List<EvalCase> results) {
    }

    /** Runs the planner over every labelled break and scores root-cause accuracy against the injected ground truth. */
    public EvalReport evaluate(String plannerName, String promptVariant) {
        Planner p = planner(plannerName);
        List<EvalCase> cases = new ArrayList<>();
        for (Break b : recon.breaks()) {
            RootCause truth = recon.groundTruth(b.id());
            AgentTrace t = p.investigate(b.id(), promptVariant);
            RootCause predicted = t.finding == null ? RootCause.UNKNOWN : t.finding.rootCause();
            cases.add(new EvalCase(b.id(), b.type(), truth, predicted, truth == predicted, t.toolCalls(),
                    t.inputTokens, t.outputTokens, t.millis));
        }
        int correct = (int) cases.stream().filter(EvalCase::correct).count();
        return new EvalReport(p.name(), promptVariant, cases.size(), correct,
                cases.isEmpty() ? 0 : (double) correct / cases.size(),
                cases.stream().mapToInt(EvalCase::toolCalls).average().orElse(0),
                cases.stream().mapToLong(EvalCase::inputTokens).sum(),
                cases.stream().mapToLong(EvalCase::outputTokens).sum(),
                cases.stream().mapToLong(EvalCase::millis).average().orElse(0), cases);
    }

    public Map<String, Object> groundTruthSummary() {
        Map<String, Object> m = new LinkedHashMap<>();
        for (Break b : recon.breaks()) {
            m.put(b.id(), recon.groundTruth(b.id()));
        }
        return m;
    }
}
