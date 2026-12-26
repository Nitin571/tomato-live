package com.tomato.live;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;

/** Runs the real app over real HTTP with a real Postgres and Redis (Docker). Offers last 2 seconds here to keep tests quick. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "tomato.eval-hooks-enabled=true", "tomato.dispatch.offer-ttl=2s", "tomato.dispatch.retry-delay=300ms",
        "tomato.dispatch.reoffer-delay=500ms", "tomato.dispatch.lost-after=1s", "tomato.dispatch.ask-again-after=1500ms", "tomato.dispatch.lost-check=300ms", "tomato.support.anthropic-api-key=", "tomato.support.gemini-api-key=",
        "tomato.admin-email=admin@test.dev", "tomato.admin-password=admin-password"})
abstract class ApiTest {
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:17.12-alpine");
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8.6.8-alpine").withExposedPorts(6379);

    static {
        PG.start();
        REDIS.start();
    }

    @DynamicPropertySource
    static void containers(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", PG::getJdbcUrl);
        r.add("spring.datasource.username", PG::getUsername);
        r.add("spring.datasource.password", PG::getPassword);
        r.add("spring.data.redis.url", () -> "redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379));
    }

    record Actor(String id, String token) {}
    record World(List<Actor> riders, Actor restaurant, Actor customer, double lat, double lng) {}
    record Res(int status, JsonNode body) {}

    static final HttpClient HTTP = HttpClient.newHttpClient();
    private static double nextLat = -60;

    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient db;

    /** Every test gets its own far-away spot on the map, so riders of one test never serve another. */
    World world(int riders, int capacity) throws Exception {
        double lat = nextLat += 2, lng = 77.6;
        JsonNode a = post("/api/eval/actors", null, Map.of("riders", riders, "restaurants", 1, "customers", 1,
                "near", Map.of("lat", lat, "lng", lng), "rider_capacity", capacity)).body();
        return new World(actors(a.get("riders")), actors(a.get("restaurants")).getFirst(), actors(a.get("customers")).getFirst(), lat, lng);
    }

    private static List<Actor> actors(JsonNode list) {
        List<Actor> out = new ArrayList<>();
        list.forEach(n -> out.add(new Actor(n.get("id").asText(), n.get("token").asText())));
        return out;
    }

    Res call(String method, String path, String token, Object body, String... headers) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json");
        if (token != null) b.header("Authorization", "Bearer " + token);
        for (int i = 0; i < headers.length; i += 2) b.header(headers[i], headers[i + 1]);
        String text = body == null ? "" : body instanceof String s ? s : json.writeValueAsString(body);
        var res = HTTP.send(b.method(method, HttpRequest.BodyPublishers.ofString(text)).build(), HttpResponse.BodyHandlers.ofString());
        return new Res(res.statusCode(), json.readTree(res.body().isBlank() ? "null" : res.body()));
    }

    Res post(String path, String token, Object body, String... headers) throws Exception { return call("POST", path, token, body, headers); }
    Res get(String path, String token) throws Exception { return call("GET", path, token, null); }

    Map<String, Object> orderBody(World w) {
        return Map.of("restaurant_id", w.restaurant().id(), "items", List.of(Map.of("name", "Pizza", "qty", 2, "price", 150.5)),
                "drop", Map.of("lat", w.lat() + 0.02, "lng", w.lng()));
    }

    String placeOrder(World w) throws Exception {
        return post("/api/orders", w.customer().token(), orderBody(w), "Idempotency-Key", UUID.randomUUID().toString()).body().get("id").asText();
    }

    Res status(String orderId, Actor who, String status) throws Exception {
        return post("/api/orders/" + orderId + "/status", who.token(), Map.of("status", status));
    }

    Res ping(Actor rider, double lat, double lng) throws Exception {
        return post("/api/riders/" + rider.id() + "/location", rider.token(), Map.of("lat", lat, "lng", lng));
    }

    static String event(String id, String orderId, Object amount) {
        return "{\"id\":\"" + id + "\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"" + orderId + "\",\"amount\":" + amount + "}}";
    }

    Res webhook(String body, String secret, long time) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(), "HmacSHA256"));
        String sig = HexFormat.of().formatHex(mac.doFinal((time + "." + body).getBytes()));
        return post("/api/payments/webhook", null, body, "X-Signature", "t=" + time + ",v1=" + sig);
    }

    static final String SECRET = "whsec_aiopen_r2_test";

    static long now() {
        return System.currentTimeMillis() / 1000;
    }

    String acceptedOrder(World w) throws Exception {
        String id = placeOrder(w);
        webhook(event("evt_" + UUID.randomUUID(), id, 301), SECRET, now());
        status(id, w.restaurant(), "ACCEPTED");
        return id;
    }

    String readyOrder(World w) throws Exception {
        String id = acceptedOrder(w);
        Res r = status(id, w.restaurant(), "READY");
        if (r.status() != 200) throw new AssertionError(r);
        return id;
    }

    /** The rider's open offer id for this order, or null. */
    String offer(Actor rider, String orderId) throws Exception {
        for (JsonNode o : get("/api/riders/" + rider.id() + "/offers", rider.token()).body().get("offers"))
            if (o.get("order_id").asText().equals(orderId)) return o.get("offer_id").asText();
        return null;
    }

    String waitForOffer(Actor rider, String orderId) throws Exception {
        String[] found = new String[1];
        eventually(() -> {
            try {
                return (found[0] = offer(rider, orderId)) != null;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        return found[0];
    }

    Res accept(Actor rider, String offerId) throws Exception {
        return post("/api/riders/" + rider.id() + "/offers/" + offerId + "/accept", rider.token(), null);
    }

    static void eventually(BooleanSupplier check) throws InterruptedException {
        long end = System.currentTimeMillis() + 10_000;
        while (!check.getAsBoolean()) {
            if (System.currentTimeMillis() > end) throw new AssertionError("Condition not met within 10 seconds");
            Thread.sleep(50);
        }
    }

    /** Runs all tasks at the same instant. */
    static <T> List<T> together(List<Callable<T>> tasks) throws Exception {
        var barrier = new CyclicBarrier(tasks.size());
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<T>> all = tasks.stream().map(t -> pool.submit(() -> {
                barrier.await();
                return t.call();
            })).toList();
            List<T> out = new ArrayList<>();
            for (var f : all) out.add(f.get());
            return out;
        }
    }
}
