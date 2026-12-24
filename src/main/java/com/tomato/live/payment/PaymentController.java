package com.tomato.live.payment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.auth.Caller;
import com.tomato.live.common.ApiException;
import com.tomato.live.common.Hashes;
import com.tomato.live.config.TomatoProperties;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/payments")
class PaymentController {
    record MockPayment(@NotNull UUID orderId) {}

    private final WebhookSignature signature;
    private final PaymentService payments;
    private final OrderService orders;
    private final ObjectMapper json;
    private final TomatoProperties props;
    private final ServletWebServerApplicationContext server;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    PaymentController(WebhookSignature signature, PaymentService payments, OrderService orders, ObjectMapper json,
                      TomatoProperties props, ServletWebServerApplicationContext server) {
        this.signature = signature;
        this.payments = payments;
        this.orders = orders;
        this.json = json;
        this.props = props;
        this.server = server;
    }

    @Operation(summary = "Payment provider webhook", description = "Needs X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, \"<t>.<raw body>\")>. "
            + "Forged or expired signatures get 401. A repeated event id gets 200 with duplicate=true and changes nothing.")
    @SecurityRequirements
    @PostMapping("/webhook")
    PaymentService.Result webhook(@RequestHeader(value = "X-Signature", required = false) String header, @RequestBody byte[] raw) {
        signature.verify(header, raw);        // checked on the exact bytes received, before reading any of it
        String id, type;
        UUID orderId;
        BigDecimal amount;
        try {
            JsonNode event = json.readTree(raw);
            id = event.path("id").asText("");
            type = event.path("type").asText("");
            if (id.isBlank() || type.isBlank()) throw new IllegalArgumentException();
            if (!type.equals("payment.succeeded")) return new PaymentService.Result(true, false, "IGNORED");
            orderId = UUID.fromString(event.path("data").path("order_id").asText());
            amount = new BigDecimal(event.path("data").path("amount").asText());
        } catch (IOException | IllegalArgumentException e) {
            throw ApiException.badRequest("INVALID_EVENT", "Expected {id, type, data: {order_id, amount}}");
        }
        return payments.succeeded(id, type, orderId, amount, Hashes.sha256(raw));
    }

    @Operation(summary = "Mock provider: pretend the customer paid",
            description = "Plays the payment company: it sends a real signed webhook to this server over HTTP.")
    @PostMapping("/mock/pay")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Map<String, String> mockPay(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody MockPayment body) {
        if (!props.payment().mockEnabled()) throw ApiException.notFound("Mock provider");
        Order order = orders.get(Caller.of(jwt), body.orderId());
        if (!Caller.of(jwt).id().equals(order.customerId())) throw ApiException.forbidden("Only the customer can pay");
        String eventId = "evt_" + UUID.randomUUID();
        sendWebhook(eventId, order);
        return Map.of("event_id", eventId);
    }

    private void sendWebhook(String eventId, Order order) {
        try {
            byte[] body = json.writeValueAsBytes(Map.of("id", eventId, "type", "payment.succeeded",
                    "data", Map.of("order_id", order.id(), "amount", order.total())));
            HttpRequest req = HttpRequest.newBuilder(URI.create("http://localhost:" + server.getWebServer().getPort() + "/api/payments/webhook"))
                    .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json")
                    .header("X-Signature", signature.sign(body, Instant.now().getEpochSecond()))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
            int status = http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
            if (status != 200) LoggerFactory.getLogger(getClass()).warn("Mock payment webhook for {} got {}", order.id(), status);
        } catch (IOException e) {
            LoggerFactory.getLogger(getClass()).warn("Mock payment webhook failed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
