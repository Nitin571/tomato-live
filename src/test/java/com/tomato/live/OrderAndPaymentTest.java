package com.tomato.live;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class OrderAndPaymentTest extends ApiTest {

    @Test
    void twentyIdenticalRequestsMakeOneOrder() throws Exception {
        World w = world(0, 2);
        Callable<Res> create = () -> post("/api/orders", w.customer().token(), orderBody(w), "Idempotency-Key", "same-key");
        List<Res> all = together(IntStream.range(0, 20).mapToObj(i -> create).toList());

        Set<String> ids = new HashSet<>();
        all.forEach(r -> ids.add(r.body().get("id").asText()));
        assertThat(ids).hasSize(1);
        assertThat(all).filteredOn(r -> r.status() == 201).hasSize(1);
        assertThat(all).filteredOn(r -> r.status() == 200).hasSize(19);
        assertThat(all.getFirst().body().get("total").decimalValue()).isEqualByComparingTo("301");
    }

    @Test
    void sameKeyWithDifferentOrderIsRefused() throws Exception {
        World w = world(0, 2);
        post("/api/orders", w.customer().token(), orderBody(w), "Idempotency-Key", "k");
        Res r = post("/api/orders", w.customer().token(), Map.of("restaurant_id", w.restaurant().id(),
                "items", List.of(Map.of("name", "Burger", "qty", 1, "price", 5))), "Idempotency-Key", "k");
        assertThat(r.status()).isEqualTo(409);
        assertThat(r.body().at("/error/code").asText()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
    }

    @Test
    void badInputGetsTheStandardError() throws Exception {
        World w = world(0, 2);
        String t = w.customer().token();
        assertThat(post("/api/orders", t, orderBody(w)).status()).as("no key").isEqualTo(400);
        assertThat(post("/api/orders", t, "{oops", "Idempotency-Key", "a").body().at("/error/code").asText()).isEqualTo("INVALID_JSON");
        Res r = post("/api/orders", t, Map.of("restaurant_id", w.restaurant().id(), "items",
                List.of(Map.of("name", "x", "qty", -1, "price", -5))), "Idempotency-Key", "b");
        assertThat(r.status()).isEqualTo(400);
        assertThat(r.body().at("/error/details")).hasSize(2);
        assertThat(r.body().at("/error/request_id").asText()).isNotBlank();
        assertThat(get("/api/orders/" + UUID.randomUUID(), t).status()).isEqualTo(404);
        assertThat(get("/api/orders/not-an-id", t).status()).isEqualTo(404);
        assertThat(get("/api/nowhere", t).body().at("/error/code").asText()).isEqualTo("NOT_FOUND");
    }

    @Test
    void valuesTheDatabaseCannotStoreAreBadInputNotAServerError() throws Exception {
        World w = world(0, 2);
        String t = w.customer().token(), id = placeOrder(w);
        Res name = post("/api/orders", t, Map.of("restaurant_id", w.restaurant().id(), "items",
                List.of(Map.of("name", "a\u0000b", "qty", 1, "price", 5))), "Idempotency-Key", "zero");
        assertThat(name.status()).as("zero byte in a name").isEqualTo(400);
        assertThat(name.body().at("/error/code").asText()).isEqualTo("VALIDATION_ERROR");
        assertThat(post("/api/auth/login", null, Map.of("email", "a\u0000@test.dev", "password", "password1")).status()).as("zero byte in an email").isEqualTo(400);
        assertThat(webhook(event("evt_huge" + id, id, 1e20), SECRET, now()).status()).as("huge amount").isEqualTo(400);
    }

    @Test
    void anItemMayBeSentWithOnlyAnIdButARealNameWins() throws Exception {
        World w = world(0, 2);
        for (String field : List.of("id", "item_id", "menuItemId", "product_id", "sku")) {
            Res r = post("/api/orders", w.customer().token(), Map.of("restaurant_id", w.restaurant().id(), "items",
                    List.of(Map.of(field, "x1", "quantity", 2, "price", 5))), "Idempotency-Key", field);
            assertThat(r.status()).as(field).isEqualTo(201);
            assertThat(r.body().at("/items/0/name").asText()).as(field).isEqualTo("x1");
        }
        Res both = post("/api/orders", w.customer().token(), "{\"restaurant_id\":\"" + w.restaurant().id()
                + "\",\"items\":[{\"name\":\"Burger\",\"id\":\"x1\",\"qty\":1,\"price\":5}]}", "Idempotency-Key", "both");
        assertThat(both.body().at("/items/0/name").asText()).isEqualTo("Burger");
    }

    @Test
    void rolesAndOwnership() throws Exception {
        World w = world(1, 2), other = world(0, 2);
        String id = placeOrder(w);
        assertThat(get("/api/orders/" + id, null).body().at("/error/code").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(get("/api/orders/" + id, "junk").status()).isEqualTo(401);
        assertThat(get("/api/orders/" + id, other.customer().token()).status()).isEqualTo(403);
        assertThat(get("/api/orders/" + id + "/track", other.customer().token()).status()).isEqualTo(403);
        assertThat(status(id, other.restaurant(), "ACCEPTED").status()).isEqualTo(403);
        assertThat(status(id, w.customer(), "ACCEPTED").status()).isEqualTo(403);
        assertThat(post("/api/orders", w.restaurant().token(), orderBody(w), "Idempotency-Key", "x").status()).isEqualTo(403);
        Actor rider = w.riders().getFirst();
        assertThat(post("/api/riders/" + rider.id() + "/location", w.customer().token(), Map.of("lat", 1, "lng", 1)).status()).isEqualTo(403);
        assertThat(ping(rider, 95, 0).status()).isEqualTo(400);
        assertThat(get("/api/ops/delays", w.customer().token()).status()).isEqualTo(403);
    }

    @Test
    void registerLoginAndAdmin() throws Exception {
        String email = UUID.randomUUID() + "@test.dev";
        Map<String, Object> body = Map.of("role", "CUSTOMER", "name", "Asha", "email", email, "password", "long-enough");
        assertThat(post("/api/auth/register", null, body).status()).isEqualTo(201);
        assertThat(post("/api/auth/register", null, body).status()).isEqualTo(409);
        assertThat(post("/api/auth/login", null, Map.of("email", email, "password", "long-enough")).status()).isEqualTo(200);
        assertThat(post("/api/auth/login", null, Map.of("email", email, "password", "wrong")).status()).isEqualTo(401);
        assertThat(post("/api/auth/register", null, Map.of("role", "ADMIN", "name", "x", "email", "x@x.dev", "password", "long-enough")).status()).isEqualTo(403);
        String admin = post("/api/auth/login", null, Map.of("email", "admin@test.dev", "password", "admin-password")).body().get("token").asText();
        assertThat(get("/api/ops/delays", admin).status()).isEqualTo(200);
        assertThat(get("/api/ops/surge", admin).body().get("level").asText()).isIn("NORMAL", "BUSY", "SURGE");
    }

    @Test
    void tooManyRequestsFromOneUserAreRefused() throws Exception {
        World w = world(0, 2), other = world(0, 2);
        String id = placeOrder(w);
        Map<String, Object> question = Map.of("order_id", id, "message", "Where is my order?");
        Res last = null;
        for (int i = 0; i < 100 && (last == null || last.status() == 200); i++) last = post("/api/support/ask", w.customer().token(), question);
        assertThat(last.status()).isEqualTo(429);
        assertThat(last.body().at("/error/code").asText()).isEqualTo("RATE_LIMITED");
        assertThat(get("/api/orders/" + id, w.customer().token()).status()).as("other pages still work").isEqualTo(200);
        assertThat(post("/api/support/ask", other.customer().token(), Map.of("order_id", placeOrder(other), "message", "Where is my order?")).status())
                .as("other users are not affected").isEqualTo(200);
    }

    @Test
    void illegalMovesAreRefused() throws Exception {
        World w = world(0, 2);
        String id = placeOrder(w);
        for (String to : List.of("READY", "PICKED_UP", "DELIVERED", "PLACED"))
            assertThat(status(id, w.restaurant(), to).body().at("/error/code").asText()).isEqualTo("ILLEGAL_TRANSITION");
        assertThat(status(id, w.restaurant(), "FLYING").status()).isEqualTo(400);
        assertThat(status(id, w.customer(), "CANCELLED").status()).isEqualTo(200);
        assertThat(status(id, w.restaurant(), "ACCEPTED").status()).isEqualTo(409);
    }

    @Test
    void paymentComesBeforeAccept() throws Exception {
        World w = world(0, 2);
        String id = placeOrder(w);
        assertThat(status(id, w.restaurant(), "ACCEPTED").body().at("/error/code").asText()).isEqualTo("PAYMENT_REQUIRED");
        post("/api/payments/mock/pay", w.customer().token(), Map.of("order_id", id));     // the mock provider calls the real webhook
        eventually(() -> {
            try {
                return get("/api/orders/" + id, w.customer().token()).body().get("payment_status").asText().equals("PAID");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        assertThat(status(id, w.restaurant(), "ACCEPTED").status()).isEqualTo(200);
        assertThat(status(id, w.customer(), "CANCELLED").body().get("payment_status").asText()).isEqualTo("REFUND_PENDING");
    }

    @Test
    void forgedAndReplayedWebhooks() throws Exception {
        World w = world(0, 2);
        String id = placeOrder(w), good = event("evt_" + id, id, 301);
        assertThat(post("/api/payments/webhook", null, good).status()).as("no signature").isEqualTo(401);
        assertThat(post("/api/payments/webhook", null, good, "X-Signature", "t=abc,v1=zz").status()).as("garbage").isEqualTo(401);
        assertThat(webhook(good, "wrong-secret", now()).status()).as("forged").isEqualTo(401);
        assertThat(webhook(good, SECRET, now() - 600).body().at("/error/code").asText()).as("old capture").isEqualTo("SIGNATURE_EXPIRED");
        assertThat(webhook(event("evt_cheap" + id, id, 1), SECRET, now()).status()).as("wrong amount").isEqualTo(400);
        assertThat(webhook("{}", SECRET, now()).status()).isEqualTo(400);
        assertThat(get("/api/orders/" + id, w.customer().token()).body().get("payment_status").asText()).isEqualTo("PENDING");

        List<Res> replays = together(IntStream.range(0, 10).<Callable<Res>>mapToObj(i -> () -> webhook(good, SECRET, now())).toList());
        assertThat(replays).allMatch(r -> r.status() == 200);
        assertThat(replays).filteredOn(r -> !r.body().get("duplicate").asBoolean()).hasSize(1);
        assertThat(db.sql("SELECT count(*) FROM order_events WHERE order_id = ?::uuid AND type = 'PAID'").param(id).query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void docsAreServed() throws Exception {
        assertThat(get("/openapi.json", null).body().at("/paths")).hasSizeGreaterThan(10);
        assertThat(get("/openapi.json", null).body().at("/components/schemas/CreateOrderRequest/properties/restaurant_id").isMissingNode()).isFalse();
    }
}
