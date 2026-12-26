package com.tomato.live.dispatch;

import com.tomato.live.common.ApiException;
import com.tomato.live.config.TomatoProperties;
import com.tomato.live.dispatch.OfferRepository.Offer;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.rider.LocationStore;
import com.tomato.live.rider.LocationStore.Nearby;
import com.tomato.live.tracking.TrackingEvents;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Decides who gets an order.
 *
 * Rules that keep it safe when many things happen at once:
 *  1. Every step first locks the order row, so one order is only ever handled by one thread.
 *  2. A capacity slot is reserved when the offer is MADE, not when it is accepted.
 *  3. Unique indexes and CHECKs in the database would refuse a mistake even if this code had a bug.
 * Locks are always taken in the same sequence (order, then rider), so two threads cannot block each other forever.
 */
@Service
public class DispatchService {
    public record Accepted(UUID offerId, UUID orderId, UUID riderId, String status, boolean alreadyAccepted) {}
    public record Rejected(UUID offerId, UUID orderId, String status) {}
    private record Job(int round, int misses) {}
    private record Choice(UUID riderId, double metres, double score) {}

    /** Someone else took the rider's last slot between looking and reserving. Roll back and look again. */
    private static class LostRace extends RuntimeException {
        LostRace() { super(null, null, false, false); }
    }

    private final OrderRepository orders;
    private final OfferRepository offers;
    private final DispatchQueue queue;
    private final LocationStore locations;
    private final SurgeService surge;
    private final TrackingEvents events;
    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final TomatoProperties.Dispatch props;

    DispatchService(OrderRepository orders, OfferRepository offers, DispatchQueue queue, LocationStore locations, SurgeService surge,
                    TrackingEvents events, JdbcClient db, TransactionTemplate tx, TomatoProperties props) {
        this.orders = orders;
        this.offers = offers;
        this.queue = queue;
        this.locations = locations;
        this.surge = surge;
        this.events = events;
        this.db = db;
        this.tx = tx;
        this.props = props.dispatch();
    }

    /** Called by the worker. Safe to call twice, late, or from several threads for the same order. */
    public void process(UUID orderId) {
        SurgeService.Level level = surge.current().level();
        for (int attempt = 1; attempt <= 20; attempt++) {
            try {
                tx.executeWithoutResult(s -> step(orderId, level));
                return;
            } catch (LostRace e) {
                // the transaction rolled back and released its locks; the next look sees the new situation
            }
        }
        tx.executeWithoutResult(s -> queue.runAgainIn(orderId, Duration.ZERO));
    }

    private void step(UUID orderId, SurgeService.Level level) {
        Order order = orders.lock(orderId).orElse(null);
        if (order == null || order.status() != OrderStatus.READY || order.riderId() != null) {
            queue.remove(orderId);
            return;
        }
        Optional<Offer> open = offers.pendingFor(orderId);
        if (open.isPresent()) {
            if (open.get().live()) {          // still thinking: come back when the time is up
                queue.runAgainIn(orderId, Duration.ofMillis(open.get().msLeft() + 5));
                return;
            }
            offers.close(open.get(), "EXPIRED");
            orders.event(orderId, "OFFER_EXPIRED", open.get().riderId(), null);
        }
        Job job = db.sql("SELECT round, misses FROM dispatch_jobs WHERE order_id = ?").param(orderId).query(Job.class).optional().orElse(null);
        if (job == null) return;

        Choice best = choose(order, job, level, null);
        // Nobody else can take it: better to ask someone who said no a while ago than to let the food go cold
        if (best == null && offers.declinedBefore(orderId, props.askAgainAfter())) best = choose(order, job, level, props.askAgainAfter());
        if (best == null) {
            nobodyFree(order, job);
            return;
        }
        if (!offers.reserveSlot(best.riderId())) throw new LostRace();
        offers.create(orderId, best.riderId(), job.round(), best.metres(), props.offerTtl());
        orders.event(orderId, "OFFERED", best.riderId(), Math.round(best.metres()) + " m away");
        db.sql("UPDATE dispatch_jobs SET misses = 0 WHERE order_id = ?").param(orderId).update();
        queue.runAgainIn(orderId, props.offerTtl().plusMillis(5));
    }

    /** Nearest rider with a free slot. The radius grows while an order keeps finding nobody. */
    private Choice choose(Order order, Job job, SurgeService.Level level, Duration askAgainAfter) {
        boolean busy = level != SurgeService.Level.NORMAL;
        double radius = Math.min(props.maxRadiusM(), props.radiusM() + props.radiusStepM() * (job.misses() + (busy ? 2 : 0)));
        double batchBonus = props.batchBonusM() * (busy ? 2 : 1);

        for (int limit : new int[]{100, 5000}) {      // usually the 100 nearest are plenty
            List<Nearby> near = locations.nearest(order.restaurant(), radius, limit);
            if (near.isEmpty()) return null;
            Map<UUID, Boolean> free = offers.free(near.stream().map(Nearby::riderId).toList(), order.id(), job.round(), askAgainAfter).stream()
                    .collect(Collectors.toMap(OfferRepository.Free::riderId, OfferRepository.Free::batchable));
            Optional<Choice> best = near.stream().filter(n -> free.containsKey(n.riderId()))
                    // Lower score wins. A rider already collecting here for the same area counts as a bit nearer (batching).
                    .map(n -> new Choice(n.riderId(), n.metres(),
                            n.metres() - (free.get(n.riderId()) ? batchBonus : 0) + (n.seeded() ? 1_000_000 : 0)))
                    .min(Comparator.comparingDouble(Choice::score));
            if (best.isPresent()) return best.get();
            if (near.size() < limit / 2) return null;      // that was everyone in range
        }
        return null;
    }

    private void nobodyFree(Order order, Job job) {
        boolean someoneTimedOut = db.sql("SELECT EXISTS (SELECT 1 FROM offers WHERE order_id = ? AND status = 'EXPIRED' AND round = ?)")
                .params(order.id(), job.round()).query(Boolean.class).single();
        if (someoneTimedOut) {     // everyone nearby was asked: start again with those who only missed the time limit
            db.sql("UPDATE dispatch_jobs SET round = round + 1, misses = misses + 1 WHERE order_id = ?").param(order.id()).update();
            queue.runAgainIn(order.id(), props.reofferDelay());
        } else {
            db.sql("UPDATE dispatch_jobs SET misses = misses + 1 WHERE order_id = ?").param(order.id()).update();
            queue.runAgainIn(order.id(), props.retryDelay());
        }
    }

    public Accepted accept(UUID riderId, UUID offerId) {
        return tx.execute(s -> {
            Offer offer = lockOrderAndLoad(riderId, offerId);
            if (offer.status().equals("ACCEPTED")) return new Accepted(offerId, offer.orderId(), riderId, "ACCEPTED", true);
            if (offer.status().equals("EXPIRED") || (offer.status().equals("PENDING") && !offer.live()))
                throw ApiException.conflict("OFFER_EXPIRED", "This offer timed out and the order has moved on");
            if (!offer.status().equals("PENDING"))
                throw ApiException.conflict("OFFER_CLOSED", "This offer is " + offer.status().toLowerCase());
            offers.accept(offer);
            queue.remove(offer.orderId());
            orders.event(offer.orderId(), "RIDER_ASSIGNED", riderId, null);
            events.orderChanged(offer.orderId());
            return new Accepted(offerId, offer.orderId(), riderId, "ACCEPTED", false);
        });
    }

    public Rejected reject(UUID riderId, UUID offerId) {
        return tx.execute(s -> {
            Offer offer = lockOrderAndLoad(riderId, offerId);
            if (offer.status().equals("ACCEPTED")) throw ApiException.conflict("OFFER_CLOSED", "You already accepted this offer");
            if (offer.status().equals("PENDING")) {
                offers.close(offer, "REJECTED");
                orders.event(offer.orderId(), "OFFER_REJECTED", riderId, null);
                queue.runAgainIn(offer.orderId(), Duration.ZERO);
            }
            return new Rejected(offerId, offer.orderId(), "REJECTED");
        });
    }

    /** The rider vanished before collecting the food: take the order back and let the worker find someone else. */
    void replaceRider(UUID orderId, UUID riderId) {
        tx.executeWithoutResult(s -> {
            Order order = orders.lock(orderId).orElseThrow();
            // Picked up, cancelled or already given to someone else in the meantime: leave it alone
            if (order.status() != OrderStatus.READY || !riderId.equals(order.riderId())) return;
            offers.takeBack(orderId, riderId);
            orders.event(orderId, "RIDER_LOST", riderId, null);
            queue.enqueue(orderId);
            events.orderChanged(orderId);
        });
    }

    /** Locks the order first, then reads the offer again: only what we see after the lock can be trusted. */
    private Offer lockOrderAndLoad(UUID riderId, UUID offerId) {
        Offer offer = offers.find(offerId).orElseThrow(() -> ApiException.notFound("Offer"));
        if (!offer.riderId().equals(riderId)) throw ApiException.forbidden("This offer was made to another rider");
        orders.lock(offer.orderId());
        return offers.find(offerId).orElseThrow();
    }
}
