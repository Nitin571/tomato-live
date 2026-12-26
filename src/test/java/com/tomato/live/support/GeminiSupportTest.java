package com.tomato.live.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import com.tomato.live.config.TomatoProperties;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Checks our side of the Gemini conversation against a stand-in server, so tests need no key. */
class GeminiSupportTest {
    private final UUID order = UUID.randomUUID();
    private final List<String> requests = new ArrayList<>();

    @Test
    void runsTheToolAndSendsItsResultBack() throws Exception {
        String answer = ask(200, toolCall(order), finalAnswer());
        assertThat(answer).isEqualTo("Your food is READY.");
        assertThat(requests).hasSize(2);
        assertThat(requests.get(1)).contains("\"signature\":\"sig\"").contains("function_result").contains("\"call_id\":\"c1\"")
                .contains("\\\"status\\\":\\\"READY\\\"");
    }

    @Test
    void anotherOrderCannotBeLookedUp() throws Exception {
        ask(200, toolCall(UUID.randomUUID()), finalAnswer());
        assertThat(requests.get(1)).contains("can be looked up here").doesNotContain("\\\"status\\\"");
    }

    @Test
    void aRefusedKeyIsAnErrorSoTheTemplateTakesOver() {
        assertThatThrownBy(() -> ask(429, "{\"error\":{\"message\":\"quota\"}}")).isInstanceOf(IllegalStateException.class).hasMessageContaining("429");
    }

    private static String toolCall(UUID id) {
        return "{\"status\":\"requires_action\",\"steps\":[{\"type\":\"thought\",\"signature\":\"sig\"},"
                + "{\"type\":\"function_call\",\"id\":\"c1\",\"name\":\"get_order_status\",\"arguments\":{\"order_id\":\"" + id + "\"}}]}";
    }

    private static String finalAnswer() {
        return "{\"status\":\"completed\",\"steps\":[{\"type\":\"model_output\",\"content\":[{\"type\":\"text\",\"text\":\"Your food is READY.\"}]}]}";
    }

    private String ask(int status, String... replies) throws Exception {
        List<String> left = new ArrayList<>(List.of(replies));
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/v1beta/interactions", x -> {
            requests.add(new String(x.getRequestBody().readAllBytes()));
            byte[] out = left.removeFirst().getBytes();
            x.sendResponseHeaders(status, out.length);
            x.getResponseBody().write(out);
            x.close();
        });
        server.start();
        try {
            var props = new TomatoProperties(null, null, false, null, null, null, null, null, null, null, null,
                    new TomatoProperties.Support(null, null, null, "test-key", "m", "http://localhost:" + server.getAddress().getPort()));
            return new GeminiSupport(props).answer("where is it?", order, (tool, id) -> "{\"status\":\"READY\"}");
        } finally {
            server.stop(0);
        }
    }
}
