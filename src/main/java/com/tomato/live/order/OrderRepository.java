package com.tomato.live.order;

import com.tomato.live.auth.Role;
import com.tomato.live.common.Geo;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class OrderRepository {
    private static final String SELECT = """
            SELECT o.*, r.name AS restaurant_name, r.lat AS restaurant_lat, r.lng AS restaurant_lng
            FROM orders o JOIN restaurants r ON r.id = o.restaurant_id\s""";

    private final JdbcClient db;

    OrderRepository(JdbcClient db) {
        this.db = db;
    }

    public Optional<Order> find(UUID id) {
        return db.sql(SELECT + "WHERE o.id = ?").param(id).query(OrderRepository::map).optional();
    }

    /**
     * Reads the order and locks its row until the transaction ends. Every change to an order starts here,
     * so two changes to the same order always happen one after the other.
     */
    public Optional<Order> lock(UUID id) {
        return db.sql(SELECT + "WHERE o.id = ? FOR UPDATE OF o").param(id).query(OrderRepository::map).optional();
    }

    public Optional<Order> findByKey(UUID customerId, String key) {
        return db.sql(SELECT + "WHERE o.customer_id = ? AND o.idempotency_key = ?").params(customerId, key)
                .query(OrderRepository::map).optional();
    }

    public Optional<Order> latestFor(UUID customerId) {
        return db.sql(SELECT + """
                WHERE o.customer_id = ?
                ORDER BY (o.status IN ('DELIVERED','CANCELLED')), o.created_at DESC LIMIT 1""")
                .param(customerId).query(OrderRepository::map).optional();
    }

    /** Newest first. The column comes from the caller's role, never from user input. */
    List<Order> listFor(Role role, UUID id) {
        String mine = switch (role) {
            case CUSTOMER -> "o.customer_id = ?";
            case RESTAURANT -> "o.restaurant_id = ?";
            case RIDER -> "o.rider_id = ?";
            case ADMIN -> "?::uuid IS NOT NULL";
        };
        return db.sql(SELECT + "WHERE " + mine + " ORDER BY o.created_at DESC LIMIT 50").param(id).query(OrderRepository::map).list();
    }

    public List<Order> openOrRecentlyLate(int limit) {
        return db.sql(SELECT + """
                WHERE o.status NOT IN ('DELIVERED','CANCELLED')
                   OR (o.status = 'DELIVERED' AND o.delivered_at > o.promised_at AND o.delivered_at > now() - interval '1 day')
                ORDER BY o.promised_at LIMIT ?""").param(limit).query(OrderRepository::map).list();
    }

    public void event(UUID orderId, String type, UUID actor, String detail) {
        db.sql("INSERT INTO order_events (order_id, type, actor_id, detail) VALUES (:o, :t, :a, :d)")
                .param("o", orderId).param("t", type).param("a", actor, java.sql.Types.OTHER)
                .param("d", detail, java.sql.Types.VARCHAR).update();
    }

    private static Order map(ResultSet rs, int row) throws SQLException {
        return new Order(rs.getObject("id", UUID.class), rs.getObject("customer_id", UUID.class),
                rs.getObject("restaurant_id", UUID.class), rs.getObject("rider_id", UUID.class),
                OrderStatus.valueOf(rs.getString("status")), rs.getString("payment_status"), rs.getString("items"),
                rs.getBigDecimal("total"), new Geo.Point(rs.getDouble("drop_lat"), rs.getDouble("drop_lng")),
                new Geo.Point(rs.getDouble("restaurant_lat"), rs.getDouble("restaurant_lng")), rs.getString("restaurant_name"),
                rs.getString("request_hash"), rs.getString("cancel_reason"), at(rs, "created_at"), at(rs, "promised_at"),
                at(rs, "paid_at"), at(rs, "accepted_at"), at(rs, "ready_at"), at(rs, "assigned_at"), at(rs, "picked_up_at"),
                at(rs, "delivered_at"), at(rs, "cancelled_at"));
    }

    private static Instant at(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }
}
