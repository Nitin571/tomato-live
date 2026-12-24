package com.tomato.live.payment;

import com.tomato.live.common.ApiException;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.tracking.TrackingEvents;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class PaymentService {
    record Result(boolean received, boolean duplicate, String outcome) {}

    private final JdbcClient db;
    private final OrderRepository orders;
    private final TrackingEvents events;

    PaymentService(JdbcClient db, OrderRepository orders, TrackingEvents events) {
        this.db = db;
        this.orders = orders;
        this.events = events;
    }

    /**
     * The event id and its effect are saved in one transaction. A repeat of the same event therefore changes nothing,
     * and a crash half way leaves nothing behind, so the provider's retry works.
     */
    @Transactional
    public Result succeeded(String eventId, String type, UUID orderId, BigDecimal amount, String payloadHash) {
        Order o = orders.lock(orderId).orElseThrow(() -> ApiException.notFound("Order"));
        int inserted = db.sql("INSERT INTO payment_events (id, type, order_id, amount, payload_hash) VALUES (?, ?, ?, ?, ?) ON CONFLICT (id) DO NOTHING")
                .params(eventId, type, orderId, amount, payloadHash).update();
        if (inserted == 0) {
            String known = db.sql("SELECT payload_hash FROM payment_events WHERE id = ?").param(eventId).query(String.class).single();
            if (!known.equals(payloadHash)) throw ApiException.conflict("EVENT_ID_REUSED", "This event id was already used with different data");
            return new Result(true, true, "ALREADY_PROCESSED");
        }
        if (amount.compareTo(o.total()) != 0)      // rolls back the insert above too
            throw ApiException.badRequest("AMOUNT_MISMATCH", "The paid amount does not match the order total");
        if (!o.paymentStatus().equals("PENDING")) return new Result(true, false, "ORDER_ALREADY_PAID");

        boolean cancelled = o.status() == OrderStatus.CANCELLED;      // money arrived after the cancel: give it back
        db.sql("UPDATE orders SET payment_status = ?, paid_at = now() WHERE id = ?")
                .params(cancelled ? "REFUND_PENDING" : "PAID", orderId).update();
        orders.event(orderId, cancelled ? "PAID_AFTER_CANCEL" : "PAID", null, eventId);
        events.orderChanged(orderId);
        return new Result(true, false, cancelled ? "REFUND_PENDING" : "PAID");
    }
}
