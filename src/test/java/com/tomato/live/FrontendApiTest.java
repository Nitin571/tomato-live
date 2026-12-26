package com.tomato.live;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/** What the web pages rely on: demo logins, menus with fixed prices, and "my orders" lists. */
@TestPropertySource(properties = {"tomato.demo.enabled=true", "tomato.demo.password=demo-password"})
class FrontendApiTest extends ApiTest {

    private String login(String who) throws Exception {
        Res r = post("/api/auth/login", null, Map.of("email", who + "@tomato.demo", "password", "demo-password"));
        assertThat(r.status()).isEqualTo(200);
        return r.body().get("token").asText();
    }

    private Res order(String token, String restaurant, String item) throws Exception {
        return call("POST", "/api/orders", token, Map.of("restaurant_id", restaurant,
                "items", List.of(Map.of("name", item, "qty", 2, "price", 1))), "Idempotency-Key", UUID.randomUUID().toString());
    }

    @Test
    void menuPricesComeFromTheServerAndListsShowOnlyMyOrders() throws Exception {
        JsonNode pizzeria = null;
        for (JsonNode r : call("GET", "/api/restaurants", null, null).body().get("restaurants"))
            if (r.get("name").asText().equals("Slow Oven")) pizzeria = r;
        assertThat(pizzeria).isNotNull();
        String customer = login("customer"), id = pizzeria.get("id").asText();

        Res created = order(customer, id, "Margherita");
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.body().get("total").asDouble()).isEqualTo(640);          // not the 1 rupee the client claimed
        assertThat(order(customer, id, "Free lunch").status()).isEqualTo(400);

        String orderId = created.body().get("id").asText();
        assertThat(orderIds(customer)).contains(orderId);
        assertThat(orderIds(login("pizza"))).contains(orderId);
        assertThat(orderIds(login("dosa"))).doesNotContain(orderId);
        assertThat(orderIds(login("rider"))).doesNotContain(orderId);
        assertThat(orderIds(login("rider2"))).doesNotContain(orderId);
        assertThat(orderIds(login("ops"))).contains(orderId);
        assertThat(call("GET", "/api/orders", null, null).status()).isEqualTo(401);
    }

    private List<String> orderIds(String token) throws Exception {
        return call("GET", "/api/orders", token, null).body().get("orders").findValuesAsText("id");
    }

    @Test
    void internalKeepAwakeIsClosedToOutsiders() throws Exception {
        assertThat(call("POST", "/api/internal/keep-awake", null, null).status()).isEqualTo(403);
    }
}
