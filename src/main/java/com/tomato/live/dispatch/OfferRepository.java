package com.tomato.live.dispatch;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** All SQL for offers and rider load. Callers hold the order's row lock (see OrderRepository.lock). */
@Repository
public class OfferRepository {
    public record OpenOffer(UUID offerId, UUID orderId, double distanceM, Instant expiresAt) {}

    /** live = still inside its time limit, judged by the database clock at this exact moment. */
    record Offer(UUID id, UUID orderId, UUID riderId, String status, boolean live, long msLeft) {}

    public record History(int asked, int declined, int timedOut) {}

    /** @param batchable already collecting an order from this restaurant that goes to the same area */
    record Free(UUID riderId, boolean batchable) {}

    private static final String OFFER = """
            SELECT id, order_id, rider_id, status, expires_at > clock_timestamp() AS live,
                   (extract(epoch FROM expires_at - clock_timestamp()) * 1000)::bigint AS ms_left FROM offers\s""";

    private final JdbcClient db;

    OfferRepository(JdbcClient db) {
        this.db = db;
    }

    public List<OpenOffer> openFor(UUID riderId) {
        return db.sql("SELECT id AS offer_id, order_id, distance_m, expires_at FROM offers WHERE rider_id = ? AND status = 'PENDING' AND expires_at > now() ORDER BY created_at")
                .param(riderId).query((rs, n) -> new OpenOffer(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        Math.round(rs.getDouble(3)), rs.getTimestamp(4).toInstant())).list();
    }

    public boolean hasPending(UUID orderId, UUID riderId) {
        return db.sql("SELECT EXISTS (SELECT 1 FROM offers WHERE order_id = ? AND rider_id = ? AND status = 'PENDING' AND expires_at > now())")
                .params(orderId, riderId).query(Boolean.class).single();
    }

    Optional<Offer> find(UUID offerId) {
        return db.sql(OFFER + "WHERE id = ?").param(offerId).query(Offer.class).optional();
    }

    Optional<Offer> pendingFor(UUID orderId) {
        return db.sql(OFFER + "WHERE order_id = ? AND status = 'PENDING'").param(orderId).query(Offer.class).optional();
    }

    public History history(UUID orderId) {
        return db.sql("SELECT count(*) AS asked, count(*) FILTER (WHERE status = 'REJECTED') AS declined, count(*) FILTER (WHERE status = 'EXPIRED') AS timed_out FROM offers WHERE order_id = ?")
                .param(orderId).query(History.class).single();
    }

    /**
     * Of these riders, who has a free slot and has not already turned this order down?
     * One who missed the time limit may be asked again next round. One who said no is left out,
     * unless askAgainAfter is given: then only a "no" newer than that counts.
     */
    List<Free> free(List<UUID> riders, UUID orderId, int round, Duration askAgainAfter) {
        return db.sql("""
                        SELECT r.id AS rider_id, EXISTS (
                                 SELECT 1 FROM orders mine JOIN orders o ON o.id = :order
                                 WHERE mine.rider_id = r.id AND mine.status = 'READY' AND mine.restaurant_id = o.restaurant_id
                                   AND abs(mine.drop_lat - o.drop_lat) < 0.015 AND abs(mine.drop_lng - o.drop_lng) < 0.015) AS batchable
                        FROM riders r
                        WHERE r.id = ANY(:riders) AND r.active_load + r.reserved_load < r.capacity
                          AND NOT EXISTS (SELECT 1 FROM offers f WHERE f.order_id = :order AND f.rider_id = r.id
                                          AND ((f.status = 'REJECTED' AND (:again::bigint IS NULL OR f.decided_at > clock_timestamp() - :again::bigint * interval '1 millisecond'))
                                               OR (f.status = 'EXPIRED' AND f.round = :round)))""")
                .param("riders", riders.toArray(UUID[]::new)).param("order", orderId).param("round", round)
                .param("again", askAgainAfter == null ? null : askAgainAfter.toMillis(), java.sql.Types.BIGINT)
                .query(Free.class).list();
    }

    /** Did someone say no to this order longer ago than this? */
    boolean declinedBefore(UUID orderId, Duration ago) {
        return db.sql("SELECT EXISTS (SELECT 1 FROM offers WHERE order_id = ? AND status = 'REJECTED' AND decided_at <= clock_timestamp() - ? * interval '1 millisecond')")
                .params(orderId, ago.toMillis()).query(Boolean.class).single();
    }

    /** Takes one capacity slot, but only if one is free right now. The check and the change are a single step. */
    boolean reserveSlot(UUID riderId) {
        return db.sql("UPDATE riders SET reserved_load = reserved_load + 1 WHERE id = ? AND active_load + reserved_load < capacity")
                .param(riderId).update() == 1;
    }

    void create(UUID orderId, UUID riderId, int round, double metres, Duration ttl) {
        db.sql("INSERT INTO offers (order_id, rider_id, round, distance_m, expires_at) VALUES (?, ?, ?, ?, clock_timestamp() + ? * interval '1 millisecond')")
                .params(orderId, riderId, round, metres, ttl.toMillis()).update();
    }

    /** Ends an open offer without accepting it, and gives the rider the slot back. */
    void close(Offer offer, String status) {
        db.sql("UPDATE offers SET status = ?, decided_at = clock_timestamp() WHERE id = ? AND status = 'PENDING'").params(status, offer.id()).update();
        db.sql("UPDATE riders SET reserved_load = reserved_load - 1 WHERE id = ?").param(offer.riderId()).update();
    }

    /** The reserved slot becomes a real one, so accepting can never push a rider over capacity. */
    void accept(Offer offer) {
        db.sql("UPDATE offers SET status = 'ACCEPTED', decided_at = clock_timestamp() WHERE id = ?").param(offer.id()).update();
        db.sql("UPDATE riders SET reserved_load = reserved_load - 1, active_load = active_load + 1 WHERE id = ?").param(offer.riderId()).update();
        db.sql("UPDATE orders SET rider_id = ?, assigned_at = clock_timestamp() WHERE id = ?").params(offer.riderId(), offer.orderId()).update();
    }

    /** Undoes an accept: the order has no rider again and the rider gets the slot back. */
    void takeBack(UUID orderId, UUID riderId) {
        db.sql("UPDATE offers SET status = 'CANCELLED' WHERE order_id = ? AND status = 'ACCEPTED'").param(orderId).update();
        db.sql("UPDATE orders SET rider_id = NULL, assigned_at = NULL WHERE id = ?").param(orderId).update();
        freeActiveSlot(riderId);
    }

    public void cancelPending(UUID orderId) {
        pendingFor(orderId).ifPresent(o -> close(o, "CANCELLED"));
    }

    public void freeActiveSlot(UUID riderId) {
        db.sql("UPDATE riders SET active_load = active_load - 1 WHERE id = ?").param(riderId).update();
    }
}
