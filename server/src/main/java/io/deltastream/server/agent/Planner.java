package io.deltastream.server.agent;

/** Drives the tool loop: either Claude (tool calling) or the deterministic offline playbook. */
public interface Planner {
    String name();

    /** Investigates one reconciliation break and records a finding through {@code submit_finding}. */
    AgentTrace investigate(String breakId, String promptVariant);

    /** Free-form assistant turn (questions about the book, natural-language trade booking previews). */
    AgentTrace chat(String message);
}
