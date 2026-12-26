package com.tomato.live.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.auth.Caller;
import com.tomato.live.auth.Role;
import com.tomato.live.common.ApiException;
import com.tomato.live.ops.DelayClassifier;
import com.tomato.live.ops.DelayService;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderService;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.order.OrderView;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The only way support can learn anything about an order. Each tool runs with the caller's own rights,
 * so neither a user nor a tricked AI can read someone else's order.
 */
@Component
class SupportTools {
    static final String STATUS = "get_order_status", DELAY = "get_delay_report", DETAILS = "get_order_details";

    private final OrderService orders;
    private final OrderRepository repository;
    private final DelayService delays;
    private final ObjectMapper json;

    SupportTools(OrderService orders, OrderRepository repository, DelayService delays, ObjectMapper json) {
        this.orders = orders;
        this.repository = repository;
        this.delays = delays;
        this.json = json;
    }

    /** The order the question is about: the one named, else the customer's latest open order. */
    UUID resolve(Caller caller, UUID named) {
        if (named != null) return orders.get(caller, named).id();
        if (!caller.is(Role.CUSTOMER)) throw ApiException.badRequest("VALIDATION_ERROR", "order_id is required");
        return repository.latestFor(caller.id()).map(Order::id).orElseThrow(() -> ApiException.notFound("Order"));
    }

    Map<String, Object> run(String tool, Caller caller, UUID orderId) {
        Order o = orders.get(caller, orderId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("order_id", o.id().toString());
        out.put("status", o.status().name());
        switch (tool) {
            case STATUS -> {
                OrderView v = orders.view(o);
                out.put("payment_status", o.paymentStatus());
                out.put("restaurant", o.restaurantName());
                out.put("rider_assigned", o.riderId() != null);
                out.put("eta_minutes", v.etaSeconds() == null ? null : minutes(v.etaSeconds()));
                out.put("delivered_at", o.deliveredAt() == null ? null : o.deliveredAt().toString());
            }
            case DELAY -> {
                DelayClassifier.Report r = delays.report(o);
                out.put("late", r.late());
                out.put("late_by_minutes", minutes(r.lateBySeconds()));
                out.put("main_reason", r.mainReason() == null ? null : r.mainReason().name());
                out.put("reasons", r.findings().stream().map(DelayClassifier.Finding::explanation).toList());
            }
            case DETAILS -> {
                out.put("restaurant", o.restaurantName());
                out.put("items", items(o));
                out.put("total", o.total());
                out.put("payment_status", o.paymentStatus());
                out.put("customer_can_cancel", o.status().next().contains(OrderStatus.CANCELLED)
                        && OrderStatus.roleMay(Role.CUSTOMER, o.status(), OrderStatus.CANCELLED));
            }
            default -> throw new IllegalArgumentException("Unknown tool " + tool);
        }
        return out;
    }

    private List<Map<String, Object>> items(Order o) {
        try {
            return json.readValue(o.itemsJson(), new TypeReference<>() {});
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    static long minutes(long seconds) {
        return (seconds + 59) / 60;
    }
}
