package com.tomato.live.tracking;

import com.tomato.live.common.Geo;
import com.tomato.live.order.Order;
import java.time.Duration;
import java.time.Instant;
import org.springframework.stereotype.Service;

/** ETA = the steps that are still left, added up. Simple on purpose, so every number can be explained. */
@Service
public class EtaService {
    /** seconds and at are null when there is nothing to wait for (cancelled). */
    public record Eta(Long seconds, Instant at) {}

    private static final double SPEED_MPS = 20 / 3.6;      // 20 km/h: a scooter in city traffic
    private static final double ROAD_FACTOR = 1.3;         // roads are about 30% longer than a straight line
    public static final long PREP = 15 * 60, FIND_RIDER = 60, REACH_RESTAURANT = 5 * 60, PICKUP = 2 * 60, HANDOVER = 60;
    private static final long PROMISE_BUFFER = 10 * 60;

    public static long ride(Geo.Point a, Geo.Point b) {
        return Math.round(Geo.metres(a, b) * ROAD_FACTOR / SPEED_MPS);
    }

    /** What we promise the customer when they order. "Late" always means later than this. */
    public Instant promise(Geo.Point restaurant, Geo.Point drop, Instant now) {
        return now.plusSeconds(PREP + FIND_RIDER + REACH_RESTAURANT + PICKUP + ride(restaurant, drop) + HANDOVER + PROMISE_BUFFER);
    }

    public Eta estimate(Order o, Geo.Point rider, Instant now) {
        long lastLeg = ride(o.restaurant(), o.drop()) + HANDOVER;
        long left = switch (o.status()) {
            case PLACED -> PREP + FIND_RIDER + REACH_RESTAURANT + PICKUP + lastLeg;
            case ACCEPTED -> remaining(PREP, o.acceptedAt(), now) + FIND_RIDER + REACH_RESTAURANT + PICKUP + lastLeg;
            case READY -> {
                if (o.riderId() == null) yield FIND_RIDER + REACH_RESTAURANT + PICKUP + lastLeg;
                yield (rider != null ? ride(rider, o.restaurant()) : REACH_RESTAURANT) + PICKUP + lastLeg;
            }
            // No live position (rider offline): fall back to the time since pickup.
            case PICKED_UP -> rider != null ? ride(rider, o.drop()) + HANDOVER : remaining(lastLeg, o.pickedUpAt(), now);
            case DELIVERED -> 0;
            case CANCELLED -> -1;
        };
        if (left < 0) return new Eta(null, null);
        return new Eta(left, o.deliveredAt() != null ? o.deliveredAt() : now.plusSeconds(left));
    }

    /** Time left of a step that should take `planned` seconds; an overdue step still needs at least a minute. */
    private static long remaining(long planned, Instant since, Instant now) {
        return Math.max(60, planned - Duration.between(since, now).toSeconds());
    }
}
