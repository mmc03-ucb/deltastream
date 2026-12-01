package io.deltastream.server;

import io.deltastream.server.agent.AgentService;
import io.deltastream.server.agent.AgentTools;
import io.deltastream.server.agent.AgentTrace;
import io.deltastream.server.agent.ClaudePlanner;
import io.deltastream.server.agent.MockPlanner;
import io.deltastream.server.domain.DemoSeeder;
import io.deltastream.server.domain.EngineService;
import io.deltastream.server.domain.InstrumentRegistry;
import io.deltastream.server.recon.Break;
import io.deltastream.server.recon.ReconService;
import io.deltastream.server.recon.RootCause;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** Offline evaluation of the investigation agent over the labelled breaks injected into the counterparty statement. */
class AgentEvalTest {
    static EngineService engine;
    static ReconService recon;
    static AgentTools tools;
    static AgentService agent;

    @BeforeAll
    static void setUp() throws Exception {
        engine = new EngineService(4, Files.createTempDirectory("ds-test").toString());
        InstrumentRegistry instruments = new InstrumentRegistry();
        new DemoSeeder(engine, instruments).seed();
        recon = new ReconService(engine, instruments, DemoSeeder.END);
        tools = new AgentTools(engine, recon, instruments);
        agent = new AgentService(new MockPlanner(tools), new ClaudePlanner(tools, "claude-opus-5-5", "high"), recon,
                "mock");
    }

    @AfterAll
    static void tearDown() {
        engine.close();
    }

    @Test
    void demoBookIsSeededWithoutRejections() {
        assertThat(engine.contracts()).hasSizeGreaterThan(30);
        assertThat(engine.projection().rejections()).isEmpty();
        assertThat(engine.replay(3).matches()).isTrue();
    }

    @Test
    void everyBreakIsAnInjectedOneAndEveryCategoryIsCovered() {
        assertThat(recon.breaks()).hasSize(8);
        Set<RootCause> causes = recon.breaks().stream().map(b -> recon.groundTruth(b.id()))
                .collect(Collectors.toSet());
        assertThat(causes).isEqualTo(EnumSet.complementOf(EnumSet.of(RootCause.UNKNOWN)));
    }

    @Test
    void offlinePlaybookIdentifiesEveryRootCause() {
        AgentService.EvalReport report = agent.evaluate("mock", null);
        report.results().forEach(r -> System.out.printf("%s %-20s expected=%-22s predicted=%-22s tools=%d%n",
                r.breakId(), r.type(), r.expected(), r.predicted(), r.toolCalls()));
        assertThat(report.cases()).isEqualTo(8);
        assertThat(report.accuracy()).isEqualTo(1.0);
        assertThat(recon.breaks()).allMatch(b -> b.status().equals("INVESTIGATED"));
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void toolsReturnErrorsInsteadOfThrowing() {
        AgentTools s = tools.session("test");
        assertThat((Map<String, Object>) (Map) s.execute("get_contract", Map.of("contract_id", 99_999))).containsKey("error");
        assertThat((Map<String, Object>) (Map) s.execute("nope", Map.of())).containsKey("error");
        assertThat((Map<String, Object>) (Map) s.execute("get_break", Map.of())).containsKey("error");
        assertThat((Map<String, Object>) (Map) s.execute("submit_finding", Map.of("break_id", "BRK-001", "root_cause", "BOGUS",
                "explanation", "x", "recommended_action", "y", "confidence", 1))).containsKey("error");
    }

    @Test
    void naturalLanguageBookingProducesATicketButBooksNothing() {
        int before = engine.contracts().size();
        AgentTrace t = agent.chat("Buy 12,500 NOVA swap at 40bp for account 104", "mock");
        assertThat(t.ticket).containsEntry("ticker", "NOVA").containsEntry("side", "BUY")
                .containsEntry("quantity", 12_500L).containsEntry("product", "EQUITY_SWAP")
                .containsEntry("account_id", 104L).containsEntry("status", "PENDING_CONFIRMATION");
        assertThat(engine.contracts()).hasSize(before);
        // "at 40bp" is a spread, not a price: the price defaults to the last close
        double lastClose = engine.lastClose(0) / 1_000_000.0;
        assertThat((Double) t.ticket.get("price")).isEqualTo(lastClose);
        assertThat((Double) t.ticket.get("spread_bps")).isEqualTo(40.0);

        AgentTrace priced = agent.chat("sell 2k SAGE CFD @ 301.5 at 60 bps account 102", "mock");
        assertThat(priced.ticket).containsEntry("price", 301.5).containsEntry("quantity", 2_000L)
                .containsEntry("side", "SELL").containsEntry("product", "CFD").containsEntry("spread_bps", 60.0);
    }

    @Test
    void financingRecomputeReproducesOurOwnSettlement() {
        for (Break b : recon.breaks()) {
            if (b.type().equals("RESET_FINANCING")) {
                @SuppressWarnings("unchecked")
                Map<String, Object> r = (Map<String, Object>) tools.session("t").execute("recompute_financing",
                        Map.of("contract_id", b.contractId(), "reset_date", b.date(), "day_count_basis", 360));
                assertThat((Double) r.get("recomputed_financing_usd")).isCloseTo(b.ours(),
                        org.assertj.core.data.Offset.offset(0.02));
            }
        }
    }
}
