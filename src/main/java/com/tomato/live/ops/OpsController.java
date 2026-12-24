package com.tomato.live.ops;

import com.tomato.live.dispatch.SurgeService;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderStatus;
import io.swagger.v3.oas.annotations.Operation;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** For the operations team. Admin only (see SecurityConfig). */
@RestController
@RequestMapping("/api/ops")
class OpsController {
    record DelayedOrder(UUID orderId, OrderStatus status, String restaurant, DelayClassifier.Report delay) {}
    record Delays(int checked, int late, Map<DelayClassifier.Reason, Integer> byReason, List<DelayedOrder> orders) {}

    private final OrderRepository orders;
    private final DelayService delays;
    private final SurgeService surge;

    OpsController(OrderRepository orders, DelayService delays, SurgeService surge) {
        this.orders = orders;
        this.delays = delays;
        this.surge = surge;
    }

    @Operation(summary = "Late orders and orders with a slow step, with reasons",
            description = "Looks at the 200 most urgent open orders plus late deliveries of the last day.")
    @GetMapping("/delays")
    Delays delays() {
        List<Order> checked = orders.openOrRecentlyLate(200);
        List<DelayedOrder> slow = checked.stream()
                .map(o -> new DelayedOrder(o.id(), o.status(), o.restaurantName(), delays.report(o)))
                .filter(d -> d.delay().mainReason() != null).toList();
        Map<DelayClassifier.Reason, Integer> byReason = new TreeMap<>();
        slow.forEach(d -> byReason.merge(d.delay().mainReason(), 1, Integer::sum));
        return new Delays(checked.size(), (int) slow.stream().filter(d -> d.delay().late()).count(), byReason, slow);
    }

    @Operation(summary = "Demand against free riders right now")
    @GetMapping("/surge")
    SurgeService.Surge surge() {
        return surge.current();
    }
}
