package io.deltastream.server;

import io.deltastream.server.agent.AgentService;
import io.deltastream.server.agent.AgentTools;
import io.deltastream.server.agent.ClaudePlanner;
import io.deltastream.server.agent.MockPlanner;
import io.deltastream.server.domain.DemoSeeder;
import io.deltastream.server.domain.EngineService;
import io.deltastream.server.domain.InstrumentRegistry;
import io.deltastream.server.recon.ReconService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AppConfig {

    /** Seeds the deterministic demo book, then builds the counterparty statement and reconciles it. */
    @Bean
    public ReconService reconService(EngineService engine, InstrumentRegistry instruments) {
        new DemoSeeder(engine, instruments).seed();
        return new ReconService(engine, instruments, DemoSeeder.END);
    }

    @Bean
    public AgentTools agentTools(EngineService engine, ReconService recon, InstrumentRegistry instruments) {
        return new AgentTools(engine, recon, instruments);
    }

    @Bean
    public AgentService agentService(AgentTools tools,
                                     ReconService recon,
                                     @Value("${deltastream.agent.mode:auto}") String mode,
                                     @Value("${deltastream.agent.model:claude-opus-5-5}") String model,
                                     @Value("${deltastream.agent.effort:high}") String effort) {
        return new AgentService(new MockPlanner(tools), new ClaudePlanner(tools, model, effort), recon, mode);
    }
}
