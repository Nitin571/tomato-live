package com.tomato.live.support;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.MessageParam;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.Tool;
import com.anthropic.models.messages.ToolResultBlockParam;
import com.anthropic.models.messages.ToolUseBlock;
import com.tomato.live.config.TomatoProperties;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** Lets Claude word the answer. Claude sees order data only by calling our tools. Used only when ANTHROPIC_API_KEY is set. */
@Component
@ConditionalOnExpression("'${tomato.support.anthropic-api-key:}' != ''")
@Order(2)
class ClaudeSupport implements AiSupport {
    private final AnthropicClient client;
    private final String model;

    ClaudeSupport(TomatoProperties props) {
        TomatoProperties.Support s = props.support();
        var builder = AnthropicOkHttpClient.builder().apiKey(s.anthropicApiKey()).timeout(Duration.ofSeconds(20)).maxRetries(1);
        if (s.baseUrl() != null && !s.baseUrl().isBlank()) builder.baseUrl(s.baseUrl());
        this.client = builder.build();
        this.model = s.model();
    }

    @Override
    public String name() {
        return "claude";
    }

    @Override
    public String answer(String question, UUID orderId, BiFunction<String, UUID, String> tools) {
        MessageCreateParams params = MessageCreateParams.builder()
                .model(model).maxTokens(4000L).system(RULES)
                .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
                .addTool(tool(SupportTools.STATUS, STATUS_HELP))
                .addTool(tool(SupportTools.DELAY, DELAY_HELP))
                .addTool(tool(SupportTools.DETAILS, DETAILS_HELP))
                .addUserMessage("order_id: " + orderId + "\n\nCustomer's question:\n" + question)
                .build();

        for (int turn = 0; turn < 4; turn++) {
            Message reply = client.messages().create(params);
            StopReason stop = reply.stopReason().orElse(null);
            if (StopReason.TOOL_USE.equals(stop)) {
                List<ContentBlockParam> results = new ArrayList<>();
                reply.content().stream().flatMap(b -> b.toolUse().stream())
                        .forEach(call -> results.add(ContentBlockParam.ofToolResult(runTool(call, orderId, tools))));
                params = params.toBuilder().addMessage(reply)
                        .addMessage(MessageParam.ofUserOfContentBlockParams(results)).build();
                continue;
            }
            if (!StopReason.END_TURN.equals(stop)) throw new IllegalStateException("Claude stopped with " + stop);
            return reply.content().stream().flatMap(b -> b.text().stream()).map(t -> t.text()).collect(Collectors.joining()).trim();
        }
        throw new IllegalStateException("Claude kept calling tools");
    }

    private static ToolResultBlockParam runTool(ToolUseBlock call, UUID expected, BiFunction<String, UUID, String> tools) {
        var result = ToolResultBlockParam.builder().toolUseId(call.id());
        try {
            Map<?, ?> input = call._input().convert(Map.class);
            UUID id = UUID.fromString(String.valueOf(input.get("order_id")));
            if (!id.equals(expected)) throw new IllegalArgumentException("Only order " + expected + " can be looked up here");
            return result.content(tools.apply(call.name(), id)).build();
        } catch (IllegalArgumentException e) {
            return result.content("Error: " + e.getMessage()).isError(true).build();
        }
    }

    private static Tool tool(String name, String description) {
        return Tool.builder().name(name).description(description)
                .inputSchema(Tool.InputSchema.builder()
                        .properties(Tool.InputSchema.Properties.builder()
                                .putAdditionalProperty("order_id", JsonValue.from(Map.of("type", "string", "description", "The order's UUID"))).build())
                        .required(List.of("order_id")).build())
                .build();
    }
}
