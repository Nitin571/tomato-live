package com.tomato.live.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tomato.live.config.TomatoProperties;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import java.util.function.BiFunction;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Lets Google Gemini word the answer. Used only when GEMINI_API_KEY is set.
 * The conversation: we send the question, Gemini asks for a tool, we run it and send the result back, Gemini answers.
 */
@Component
@Order(1)
@ConditionalOnExpression("'${tomato.support.gemini-api-key:}' != ''")
class GeminiSupport implements AiSupport {
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final URI url;
    private final String key, model;

    GeminiSupport(TomatoProperties props) {
        TomatoProperties.Support s = props.support();
        this.url = URI.create(s.geminiBaseUrl() + "/v1beta/interactions");
        this.key = s.geminiApiKey().trim();
        this.model = s.geminiModel();
    }

    @Override
    public String name() {
        return "gemini";
    }

    @Override
    public String answer(String question, UUID orderId, BiFunction<String, UUID, String> tools) {
        ArrayNode history = json.createArrayNode();
        history.addObject().put("type", "user_input").put("content", "order_id: " + orderId + "\n\nCustomer's question:\n" + question);

        for (int turn = 0; turn < 4; turn++) {
            JsonNode reply = send(history);
            StringBuilder text = new StringBuilder();
            boolean usedTool = false;
            for (JsonNode step : reply.path("steps")) history.add(step);     // Gemini needs its own steps back, unchanged
            for (JsonNode step : reply.path("steps")) {
                switch (step.path("type").asText()) {
                    case "function_call" -> {
                        history.add(runTool(step, orderId, tools));
                        usedTool = true;
                    }
                    case "model_output" -> step.path("content").forEach(part -> text.append(part.path("text").asText("")));
                    default -> {}                                            // its private thinking
                }
            }
            if (usedTool) continue;
            String status = reply.path("status").asText();
            if (!status.equals("completed")) throw new IllegalStateException("Gemini stopped with " + status);
            return text.toString().trim();
        }
        throw new IllegalStateException("Gemini kept calling tools");
    }

    private ObjectNode runTool(JsonNode call, UUID expected, BiFunction<String, UUID, String> tools) {
        String result;
        try {
            // Only the order this customer asked about, whatever the model says
            if (!expected.toString().equalsIgnoreCase(call.path("arguments").path("order_id").asText()))
                throw new IllegalArgumentException("Only order " + expected + " can be looked up here");
            result = tools.apply(call.path("name").asText(), expected);
        } catch (IllegalArgumentException e) {
            result = json.createObjectNode().put("error", e.getMessage()).toString();
        }
        ObjectNode out = json.createObjectNode().put("type", "function_result")
                .put("name", call.path("name").asText()).put("call_id", call.path("id").asText());
        out.putArray("result").addObject().put("type", "text").put("text", result);
        return out;
    }

    private JsonNode send(ArrayNode history) {
        ObjectNode body = json.createObjectNode().put("model", model).put("store", false).put("system_instruction", RULES);
        body.set("input", history);
        ArrayNode tools = body.putArray("tools");
        addTool(tools, SupportTools.STATUS, STATUS_HELP);
        addTool(tools, SupportTools.DELAY, DELAY_HELP);
        addTool(tools, SupportTools.DETAILS, DETAILS_HELP);
        try {
            HttpResponse<String> res = http.send(HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json").header("x-goog-api-key", key)
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
            JsonNode reply = json.readTree(res.body());
            if (res.statusCode() != 200)
                throw new IllegalStateException("Gemini answered " + res.statusCode() + ": " + (reply.isArray() ? reply.path(0) : reply).path("error").path("message").asText());
            return reply;
        } catch (IOException e) {
            throw new IllegalStateException("Gemini could not be reached", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted", e);
        }
    }

    private static void addTool(ArrayNode tools, String name, String description) {
        ObjectNode parameters = tools.addObject().put("type", "function").put("name", name).put("description", description)
                .putObject("parameters").put("type", "object");
        parameters.putObject("properties").putObject("order_id").put("type", "string").put("description", "The order's UUID");
        parameters.putArray("required").add("order_id");
    }
}
