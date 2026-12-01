package io.deltastream.server.recon;

/** Outcome of a break investigation (submitted by the agent through its {@code submit_finding} tool). */
public record Finding(String breakId, RootCause rootCause, String explanation, String recommendedAction,
                      double confidence, String investigator) {
}
