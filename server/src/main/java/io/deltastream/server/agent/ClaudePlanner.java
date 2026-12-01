package io.deltastream.server.agent;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.models.messages.CacheControlEphemeral;
import com.anthropic.models.messages.ContentBlock;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.TextBlockParam;
import com.anthropic.models.messages.Tool;
import com.anthropic.models.messages.ToolResultBlockParam;
import com.anthropic.models.messages.ToolUseBlock;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Break-investigation and trade-booking agent on the Claude Messages API with a hand-written tool loop. The loop is
 * ours (not a hosted agent) because every tool reads in-process engine state, and so the offline planner can share
 * the exact tool surface. The system prompt and tool list are stable and cached; skills are loaded on demand through
 * the {@code load_skill} tool (progressive disclosure) instead of being stuffed into the prompt.
 */
public final class ClaudePlanner implements Planner {
    private static final int MAX_TURNS = 16;
    private static final int MAX_TOOL_RESULT_CHARS = 12_000;

    private final AgentTools tools;
    private final String model;
    private final OutputConfig.Effort effort;
    private final ObjectMapper json = new ObjectMapper();
    private volatile AnthropicClient client;

    public ClaudePlanner(AgentTools tools, String model, String effort) {
        this.tools = tools;
        this.model = model;
        this.effort = switch (effort.toLowerCase()) {
            case "low" -> OutputConfig.Effort.LOW;
            case "medium" -> OutputConfig.Effort.MEDIUM;
            case "xhigh" -> OutputConfig.Effort.XHIGH;
            case "max" -> OutputConfig.Effort.MAX;
            default -> OutputConfig.Effort.HIGH;
        };
    }

    @Override
    public String name() {
        return "claude";
    }

    private AnthropicClient client() {
        if (client == null) {
            synchronized (this) {
                if (client == null) {
                    client = AnthropicOkHttpClient.fromEnv();
                }
            }
        }
        return client;
    }

    static String prompt(String name) {
        try (InputStream in = ClaudePlanner.class.getResourceAsStream("/prompts/" + name + ".md")) {
            if (in == null) {
                throw new IllegalArgumentException("unknown prompt " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private List<Tool> sdkTools(boolean investigation) {
        List<Tool> out = new ArrayList<>();
        for (AgentTools.ToolDef def : tools.definitions()) {
            if (investigation && (def.name().equals("preview_trade") || def.name().equals("list_instruments"))) {
                continue;
            }
            Tool.InputSchema.Properties.Builder props = Tool.InputSchema.Properties.builder();
            def.properties().forEach((k, v) -> props.putAdditionalProperty(k, JsonValue.from(v)));
            Tool.InputSchema.Builder schema = Tool.InputSchema.builder().properties(props.build())
                    .required(def.required());
            if (def.strict()) {
                schema.putAdditionalProperty("additionalProperties", JsonValue.from(false));
            }
            Tool.Builder tool = Tool.builder().name(def.name()).description(def.description())
                    .inputSchema(schema.build());
            if (def.strict()) {
                tool.strict(true);
            }
            out.add(tool.build());
        }
        return out;
    }

    @Override
    public AgentTrace investigate(String breakId, String promptVariant) {
        String variant = promptVariant == null || promptVariant.isBlank() ? "investigator-v2" : promptVariant;
        return run(prompt(variant), "Investigate reconciliation break " + breakId
                + ". Determine the root cause, verify it numerically with the tools, then call submit_finding.",
                true, variant);
    }

    @Override
    public AgentTrace chat(String message) {
        return run(prompt("assistant"), message, false, "assistant");
    }

    private AgentTrace run(String system, String userMessage, boolean investigation, String variant) {
        long t0 = System.currentTimeMillis();
        AgentTools session = tools.session("claude:" + model + ":" + variant);
        AgentTrace trace = new AgentTrace(name(), model);
        MessageCreateParams.Builder params = MessageCreateParams.builder()
                .model(model)
                .maxTokens(16_000L)
                .outputConfig(OutputConfig.builder().effort(effort).build())
                .systemOfTextBlockParams(List.of(TextBlockParam.builder().text(system)
                        .cacheControl(CacheControlEphemeral.builder().build()).build()))
                .addUserMessage(userMessage);
        sdkTools(investigation).forEach(params::addTool);

        try {
            for (int turn = 0; turn < MAX_TURNS; turn++) {
                Message response = client().messages().create(params.build());
                trace.inputTokens += response.usage().inputTokens();
                trace.outputTokens += response.usage().outputTokens();
                trace.cacheReadTokens += response.usage().cacheReadInputTokens().orElse(0L);
                params.addMessage(response);

                List<ToolUseBlock> toolUses = new ArrayList<>();
                StringBuilder text = new StringBuilder();
                for (ContentBlock block : response.content()) {
                    block.text().ifPresent(t -> text.append(t.text()));
                    block.toolUse().ifPresent(toolUses::add);
                }
                if (!text.isEmpty()) {
                    trace.steps.add(new AgentTrace.Step("text", null, null, null, text.toString(), 0));
                    trace.answer = text.toString();
                }
                StopReason stop = response.stopReason().orElse(null);
                trace.stopReason = stop == null ? "unknown" : stop.toString();
                if (stop != null && stop.equals(StopReason.REFUSAL)) {
                    trace.answer = "The model declined this request.";
                    break;
                }
                if (toolUses.isEmpty() || (stop != null && stop.equals(StopReason.MAX_TOKENS))) {
                    break;
                }

                List<ContentBlockParam> results = new ArrayList<>();
                for (ToolUseBlock use : toolUses) {
                    long s0 = System.nanoTime();
                    @SuppressWarnings("unchecked")
                    Map<String, Object> input = use._input().convert(Map.class);
                    Object output = session.execute(use.name(), input == null ? Map.of() : input);
                    String serialized = toJson(output);
                    boolean isError = output instanceof Map<?, ?> m && m.containsKey("error");
                    trace.steps.add(new AgentTrace.Step("tool_call", use.name(), input, output, null,
                            (System.nanoTime() - s0) / 1_000_000));
                    results.add(ContentBlockParam.ofToolResult(ToolResultBlockParam.builder()
                            .toolUseId(use.id())
                            .content(serialized)
                            .isError(isError)
                            .build()));
                }
                params.addUserMessageOfContentBlockParams(results);
                if (investigation && session.submittedFinding() != null) {
                    trace.stopReason = "finding_submitted";
                    break;
                }
            }
        } catch (AnthropicServiceException ex) {
            trace.stopReason = "api_error";
            trace.answer = "Claude API error (" + ex.statusCode() + "): " + ex.getMessage();
        }
        trace.finding = session.submittedFinding();
        trace.ticket = session.tradeTicket();
        trace.millis = System.currentTimeMillis() - t0;
        return trace;
    }

    private String toJson(Object o) {
        try {
            String s = json.writeValueAsString(o);
            return s.length() > MAX_TOOL_RESULT_CHARS
                    ? s.substring(0, MAX_TOOL_RESULT_CHARS) + "...(truncated)" : s;
        } catch (JsonProcessingException ex) {
            return "{\"error\":\"serialization failed\"}";
        }
    }
}
