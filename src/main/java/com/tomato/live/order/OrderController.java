package com.tomato.live.order;

import com.tomato.live.auth.Caller;
import com.tomato.live.common.ApiException;
import com.tomato.live.tracking.TrackingGateway;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/orders")
class OrderController {
    record StatusChange(@NotBlank String status, @Size(max = 300) String reason) {}

    private final OrderService service;
    private final TrackingGateway tracking;

    OrderController(OrderService service, TrackingGateway tracking) {
        this.service = service;
        this.tracking = tracking;
    }

    @Operation(summary = "Place an order (customer)",
            description = "201 for a new order. Sending the same Idempotency-Key again returns the same order with 200. "
                    + "`drop` may be left out if the customer has a saved address.")
    @PostMapping
    ResponseEntity<OrderView> create(@AuthenticationPrincipal Jwt jwt, @RequestHeader("Idempotency-Key") String key,
                                     @Valid @RequestBody CreateOrderRequest body) {
        OrderService.Created c = service.create(Caller.of(jwt), key, body);
        return ResponseEntity.status(c.replayed() ? 200 : 201).header("Idempotency-Replayed", String.valueOf(c.replayed()))
                .body(service.view(c.order()));
    }

    record Orders(List<OrderView> orders) {}

    @Operation(summary = "My latest 50 orders", description = "What I ordered, what my restaurant received, or what I deliver. Admins see all.")
    @GetMapping
    Orders list(@AuthenticationPrincipal Jwt jwt) {
        return new Orders(service.list(Caller.of(jwt)));
    }

    @Operation(summary = "Get one order with live rider location and ETA")
    @GetMapping("/{orderId}")
    OrderView get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID orderId) {
        return service.view(service.get(Caller.of(jwt), orderId));
    }

    @Operation(summary = "Move an order to its next status",
            description = "PLACED → ACCEPTED → READY (restaurant), READY → PICKED_UP → DELIVERED (assigned rider). "
                    + "CANCELLED: customer before READY, restaurant before PICKED_UP. Illegal moves return 409.")
    @PostMapping("/{orderId}/status")
    OrderView status(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID orderId, @Valid @RequestBody StatusChange body) {
        OrderStatus to = Arrays.stream(OrderStatus.values())
                .filter(s -> s.name().equals(body.status().trim().toUpperCase(Locale.ROOT))).findFirst()
                .orElseThrow(() -> ApiException.badRequest("VALIDATION_ERROR",
                        "status must be one of " + Arrays.toString(OrderStatus.values())));
        return service.view(service.changeStatus(Caller.of(jwt), orderId, to, body.reason()));
    }

    @Operation(summary = "Live tracking stream (Server-Sent Events)",
            description = "Events: snapshot, status, location, eta. Each carries the full current state. "
                    + "Browsers may pass the token as ?token= because EventSource cannot send headers.")
    @GetMapping(value = "/{orderId}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter track(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID orderId, HttpServletResponse res) {
        service.get(Caller.of(jwt), orderId);         // 404 or 403 before the stream opens
        res.setHeader("Cache-Control", "no-cache");
        res.setHeader("X-Accel-Buffering", "no");     // tells nginx-style proxies not to hold events back
        return tracking.subscribe(orderId);
    }
}
