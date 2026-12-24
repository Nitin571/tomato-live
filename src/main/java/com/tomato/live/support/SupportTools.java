package com.tomato.live.support;

import com.tomato.live.auth.Caller;
import com.tomato.live.auth.Role;
import com.tomato.live.common.ApiException;
import com.tomato.live.ops.DelayClassifier;
import com.tomato.live.ops.DelayService;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderService;
import com.tomato.live.order.OrderView;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The only way support can learn anything about an order. Each tool runs with the caller's own rights,
 * so neither a user nor a tricked AI can read someone else's order.
 */
@Component
class SupportTools {
    static final String STATUS = "get_order_status", DELAY = "get_delay_report";

    private final OrderService orders;
    private final OrderRepository repository;
    private final DelayService delays;

    SupportTools(OrderService orders, OrderRepository repository, DelayService delays) {
        this.orders = orders;
        this.repository = repository;
        this.delays = delays;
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
            default -> throw new IllegalArgumentException("Unknown tool " + tool);
        }
        return out;
    }

    static long minutes(long seconds) {
        return (seconds + 59) / 60;
    }
}
