package io.deltastream.server.recon;

/** A reconciliation break: our settled amount vs the counterparty statement for one (contract, date, type). */
public record Break(String id, long contractId, String ticker, String product, String side, String date,
                   String type, double ours, double theirs, double difference, String status, Finding finding) {

    public Break withFinding(Finding f) {
        return new Break(id, contractId, ticker, product, side, date, type, ours, theirs, difference, "INVESTIGATED",
                f);
    }
}
