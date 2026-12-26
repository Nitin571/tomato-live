package com.tomato.live.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import com.tomato.live.config.TomatoProperties;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Checks our side of the Claude conversation against a fake Claude server: no key, no cost. */
class ClaudeSupportTest {

    @Test
    void runsTheToolAndSendsItsResultBack() throws Exception {
        UUID order = UUID.randomUUID();
        List<String> requests = new ArrayList<>();
        String common = "\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"m\",\"stop_sequence\":null,\"usage\":{\"input_tokens\":1,\"output_tokens\":1}";
        List<String> replies = new ArrayList<>(List.of(
                "{" + common + ",\"stop_reason\":\"tool_use\",\"content\":[{\"type\":\"tool_use\",\"id\":\"tu_1\",\"name\":\"get_order_status\",\"input\":{\"order_id\":\"" + order + "\"}}]}",
                "{" + common + ",\"stop_reason\":\"end_turn\",\"content\":[{\"type\":\"text\",\"text\":\"Your food is READY.\"}]}"));
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/v1/messages", x -> {
            requests.add(new String(x.getRequestBody().readAllBytes()));
            byte[] out = replies.removeFirst().getBytes();
            x.getResponseHeaders().add("Content-Type", "application/json");
            x.sendResponseHeaders(200, out.length);
            x.getResponseBody().write(out);
            x.close();
        });
        server.start();
        try {
            var props = new TomatoProperties(null, null, false, null, null, null, null, null, null, null, null,
                    new TomatoProperties.Support("test-key", "claude-opus-5-6", "http://localhost:" + server.getAddress().getPort(), null, null, null));
            String answer = new ClaudeSupport(props).answer("where is it?", order, (tool, id) -> "{\"status\":\"READY\"}");
            assertThat(answer).isEqualTo("Your food is READY.");
            assertThat(requests).hasSize(2);
            assertThat(requests.get(1)).contains("tool_result").contains("tu_1").contains("\\\"status\\\":\\\"READY\\\"");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void inventedFactsAreCaught() {
        var calls = List.of(new SupportService.ToolCall("get_order_status", Map.of("status", "READY", "eta_minutes", 12L)));
        assertThat(SupportService.grounded("Your food is READY, about 12 minutes left.", calls)).isTrue();
        assertThat(SupportService.grounded("Your order is DELIVERED.", calls)).isFalse();
        assertThat(SupportService.grounded("Your food is READY, 5 minutes left.", calls)).isFalse();
        assertThat(SupportService.grounded("It is on its way!", calls)).isFalse();
        assertThat(SupportService.grounded("Your food is READY.", List.of())).isFalse();
    }

    @Test
    void inventedPricesAreCaught() {
        var calls = List.of(new SupportService.ToolCall("get_order_details", Map.of("status", "READY", "total", new BigDecimal("190.00"),
                "items", List.of(Map.of("name", "Podi idli", "qty", 2, "price", 95)))));
        assertThat(SupportService.grounded("2 × Podi idli at ₹95 each, ₹190 in total. It is READY.", calls)).isTrue();
        assertThat(SupportService.grounded("The total is ₹150 and it is READY.", calls)).isFalse();
    }

    @Test
    void generalAnswersSayNothingAboutAnOrder() {
        assertThat(SupportService.general("hello", "Hi! How can I help with your order today?")).isTrue();
        assertThat(SupportService.general("What is a dosa?", "A thin, crisp pancake made from rice and lentils.")).isTrue();
        assertThat(SupportService.general("hello", "Hi! Your order is almost there.")).isFalse();
        assertThat(SupportService.general("where is my order?", "Very close!")).isFalse();
        assertThat(SupportService.general("hello", "It was delivered.")).isFalse();
        assertThat(SupportService.general("hello", "It takes 10 minutes.")).isFalse();
        assertThat(SupportService.general("how much is a dosa?", "It costs ₹80.")).isFalse();
    }
}
