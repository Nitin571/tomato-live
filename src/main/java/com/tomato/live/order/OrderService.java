package com.tomato.live.order;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.auth.Caller;
import com.tomato.live.auth.Role;
import com.tomato.live.common.ApiException;
import com.tomato.live.common.Geo;
import com.tomato.live.common.Hashes;
import com.tomato.live.config.TomatoProperties;
import com.tomato.live.dispatch.DispatchQueue;
import com.tomato.live.dispatch.OfferRepository;
import com.tomato.live.rider.LocationStore;
import com.tomato.live.tracking.EtaService;
import com.tomato.live.tracking.TrackingEvents;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OrderService {
    /** Test restaurants have no menu. In test mode an item sent to them without a price costs this much. */
    private static final BigDecimal TEST_ITEM_PRICE = new BigDecimal("100");

    public record Created(Order order, boolean replayed) {}

    private final JdbcClient db;
    private final OrderRepository orders;
    private final OfferRepository offers;
    private final DispatchQueue queue;
    private final LocationStore locations;
    private final EtaService etas;
    private final TrackingEvents events;
    private final ObjectMapper json;
    private final TomatoProperties props;

    OrderService(JdbcClient db, OrderRepository orders, OfferRepository offers, DispatchQueue queue, LocationStore locations,
                 EtaService etas, TrackingEvents events, ObjectMapper json, TomatoProperties props) {
        this.db = db;
        this.orders = orders;
        this.offers = offers;
        this.queue = queue;
        this.locations = locations;
        this.etas = etas;
        this.events = events;
        this.json = json;
        this.props = props;
    }

    /**
     * Creates the order once per (customer, Idempotency-Key). The UNIQUE constraint decides the winner,
     * so even 50 identical requests at the same moment make one order.
     */
    @Transactional
    public Created create(Caller caller, String key, CreateOrderRequest req) {
        if (!caller.is(Role.CUSTOMER)) throw ApiException.forbidden("Only customers can place orders");
        if (key.isBlank() || key.length() > 200)
            throw ApiException.badRequest("VALIDATION_ERROR", "Idempotency-Key must be 1 to 200 characters");
        String hash = Hashes.sha256(write(req).getBytes(StandardCharsets.UTF_8));

        Optional<Order> earlier = orders.findByKey(caller.id(), key);
        if (earlier.isPresent()) return replay(earlier.get(), hash);

        Geo.Point restaurant = point("SELECT lat, lng FROM restaurants WHERE id = ?", req.restaurantId())
                .orElseThrow(() -> ApiException.notFound("Restaurant"));
        Geo.Point drop = req.drop() != null ? req.drop()
                : point("SELECT lat, lng FROM customers WHERE id = ? AND lat IS NOT NULL", caller.id())
                .orElseThrow(() -> ApiException.badRequest("VALIDATION_ERROR", "drop {lat, lng} is required, you have no saved address"));

        List<CreateOrderRequest.Item> items = priced(req);
        BigDecimal total = items.stream().map(i -> i.price().multiply(BigDecimal.valueOf(i.qty())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        Instant promised = etas.promise(restaurant, drop, Instant.now());

        Optional<UUID> id = db.sql("""
                        INSERT INTO orders (customer_id, restaurant_id, items, total, drop_lat, drop_lng, idempotency_key, request_hash, promised_at)
                        VALUES (?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT (customer_id, idempotency_key) DO NOTHING RETURNING id""")
                .params(caller.id(), req.restaurantId(), write(items), total, drop.lat(), drop.lng(), key, hash, Timestamp.from(promised))
                .query(UUID.class).optional();
        // No row came back: another request with the same key won the race and has committed. Return its order.
        if (id.isEmpty()) return replay(orders.findByKey(caller.id(), key).orElseThrow(), hash);

        orders.event(id.get(), "PLACED", caller.id(), null);
        return new Created(orders.find(id.get()).orElseThrow(), false);
    }

    private static Created replay(Order order, String hash) {
        if (!order.requestHash().equals(hash))
            throw ApiException.conflict("IDEMPOTENCY_KEY_REUSED", "This Idempotency-Key was already used for a different order");
        return new Created(order, true);
    }

    /** A restaurant with a menu decides its own prices. Without one (test restaurants) the request's price counts. */
    private List<CreateOrderRequest.Item> priced(CreateOrderRequest req) {
        Map<String, BigDecimal> menu = new HashMap<>();
        db.sql("SELECT name, price FROM menu_items WHERE restaurant_id = ?").param(req.restaurantId())
                .query(rs -> { menu.put(rs.getString(1), rs.getBigDecimal(2)); });
        if (menu.isEmpty()) return req.items().stream().map(this::clientPriced).toList();
        return req.items().stream().map(i -> {
            if (!menu.containsKey(i.name())) throw ApiException.badRequest("NOT_ON_MENU", "This restaurant does not sell " + i.name());
            return new CreateOrderRequest.Item(i.name(), i.qty(), menu.get(i.name()));
        }).toList();
    }

    private CreateOrderRequest.Item clientPriced(CreateOrderRequest.Item i) {
        if (i.price() != null) return i;
        if (!props.evalHooksEnabled()) throw ApiException.badRequest("VALIDATION_ERROR", "items.price is required");
        return new CreateOrderRequest.Item(i.name(), i.qty(), TEST_ITEM_PRICE);
    }

    @Transactional
    public Order changeStatus(Caller caller, UUID orderId, OrderStatus to, String reason) {
        Order o = orders.lock(orderId).orElseThrow(() -> ApiException.notFound("Order"));
        requireParty(caller, o);
        OrderStatus from = o.status();
        if (!from.next().contains(to))
            throw ApiException.conflict("ILLEGAL_TRANSITION", "An order cannot go from " + from + " to " + to);
        if (!OrderStatus.roleMay(caller.role(), from, to))
            throw ApiException.forbidden("A " + caller.role().name().toLowerCase() + " cannot move an order from " + from + " to " + to);
        if (to == OrderStatus.ACCEPTED && !o.paid())
            throw ApiException.conflict("PAYMENT_REQUIRED", "The order cannot be accepted before its payment succeeds");
        if (to == OrderStatus.PICKED_UP && o.riderId() == null)
            throw ApiException.conflict("NO_RIDER_ASSIGNED", "No rider has accepted this order yet");

        // enum names, never user text, so building the column name is safe
        db.sql("UPDATE orders SET status = ?, " + to.name().toLowerCase() + "_at = clock_timestamp() WHERE id = ?")
                .params(to.name(), orderId).update();

        switch (to) {
            case READY -> queue.enqueue(orderId);     // same transaction: READY and its job are saved together or not at all
            case DELIVERED -> offers.freeActiveSlot(o.riderId());
            case CANCELLED -> cancel(o, reason);
            default -> {}
        }
        orders.event(orderId, to.name(), caller.id(), to == OrderStatus.CANCELLED ? reason : null);
        events.orderChanged(orderId);
        return orders.find(orderId).orElseThrow();
    }

    private void cancel(Order o, String reason) {
        db.sql("UPDATE orders SET cancel_reason = :r, payment_status = CASE payment_status WHEN 'PAID' THEN 'REFUND_PENDING' ELSE payment_status END WHERE id = :id")
                .param("r", reason, java.sql.Types.VARCHAR).param("id", o.id()).update();
        queue.remove(o.id());
        offers.cancelPending(o.id());
        if (o.riderId() != null) offers.freeActiveSlot(o.riderId());
    }

    @Transactional(readOnly = true)
    public Order get(Caller caller, UUID orderId) {
        Order o = orders.find(orderId).orElseThrow(() -> ApiException.notFound("Order"));
        // A rider deciding on an offer may look at the order too.
        if (!(caller.is(Role.RIDER) && offers.hasPending(orderId, caller.id()))) requireParty(caller, o);
        return o;
    }

    /** My latest orders. Without live rider positions: those come from the single order and the tracking stream. */
    @Transactional(readOnly = true)
    public List<OrderView> list(Caller caller) {
        Instant now = Instant.now();
        return orders.listFor(caller.role(), caller.id()).stream().map(o -> OrderView.of(o, null, etas.estimate(o, null, now))).toList();
    }

    public OrderView view(Order o) {
        Geo.Point rider = o.riderId() == null || o.status().isFinal() ? null : locations.find(o.riderId()).orElse(null);
        return OrderView.of(o, rider, etas.estimate(o, rider, Instant.now()));
    }

    private static void requireParty(Caller caller, Order o) {
        boolean ok = switch (caller.role()) {
            case CUSTOMER -> caller.id().equals(o.customerId());
            case RESTAURANT -> caller.id().equals(o.restaurantId());
            case RIDER -> caller.id().equals(o.riderId());
            case ADMIN -> true;
        };
        if (!ok) throw ApiException.forbidden("This order is not yours");
    }

    private Optional<Geo.Point> point(String sql, UUID id) {
        return db.sql(sql).param(id).query((rs, n) -> new Geo.Point(rs.getDouble(1), rs.getDouble(2))).optional();
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
