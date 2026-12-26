package com.tomato.live.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import com.tomato.live.config.TomatoProperties;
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
}
