package io.deltastream.server.domain;

/** Reference data for an underlying. Tickers are fictional; prices are simulated. */
public record Instrument(int id, String ticker, String name, String sector, double initialPrice) {
}
