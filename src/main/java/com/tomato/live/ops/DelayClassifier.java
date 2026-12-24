package com.tomato.live.ops;

import com.tomato.live.dispatch.OfferRepository;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.tracking.EtaService;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Says why an order is late, using only its recorded times: each step has a time limit,
 * and the step that went furthest over its limit is the main reason. No AI, no guessing.
 */
@Component
public class DelayClassifier {
    public enum Reason {
        PAYMENT_PENDING("payment has not been confirmed yet"),
        RESTAURANT_SLOW_TO_ACCEPT("the restaurant took long to accept the order"),
        KITCHEN_SLOW("the kitchen needs more time than planned"),
        NO_RIDER_AVAILABLE("no free rider was near the restaurant"),
        RIDERS_NOT_RESPONDING("riders who were asked did not take the order in time"),
        RIDER_OFFLINE("the rider's app stopped sending its location"),
        RIDER_SLOW_TO_PICK_UP("the rider took long to collect the food"),
        SLOW_ON_THE_ROAD("the ride to you is taking longer than planned"),
        SMALL_DELAYS("several steps each took a little longer than planned");

        public final String text;

        Reason(String text) {
            this.text = text;
        }
    }

    public record Finding(Reason reason, String explanation, long secondsOver) {}
    public record Report(boolean late, long lateBySeconds, Reason mainReason, List<Finding> findings) {}

    private static final long PAY = 5 * 60, ACCEPT = 5 * 60, ASSIGN = 2 * 60, PICK_UP = 10 * 60;

    /** @param expectedAt when the food arrived, or our current ETA */
    public Report classify(Order o, OfferRepository.History offers, boolean riderOnline, Instant expectedAt, Instant now) {
        if (o.status() == OrderStatus.CANCELLED) return new Report(false, 0, null, List.of());
        List<Finding> found = new ArrayList<>();
        step(found, Reason.PAYMENT_PENDING, o.createdAt(), o.paidAt(), PAY, now);
        step(found, Reason.RESTAURANT_SLOW_TO_ACCEPT, o.paidAt(), o.acceptedAt(), ACCEPT, now);
        step(found, Reason.KITCHEN_SLOW, o.acceptedAt(), o.readyAt(), EtaService.PREP, now);
        step(found, offers.asked() == 0 ? Reason.NO_RIDER_AVAILABLE : Reason.RIDERS_NOT_RESPONDING, o.readyAt(), o.assignedAt(), ASSIGN, now);
        step(found, Reason.RIDER_SLOW_TO_PICK_UP, o.assignedAt(), o.pickedUpAt(), PICK_UP, now);
        long ride = EtaService.ride(o.restaurant(), o.drop()) + EtaService.HANDOVER;
        step(found, Reason.SLOW_ON_THE_ROAD, o.pickedUpAt(), o.deliveredAt(), ride * 3 / 2, now);
        if (o.riderId() != null && !o.status().isFinal() && !riderOnline)
            found.add(new Finding(Reason.RIDER_OFFLINE, Reason.RIDER_OFFLINE.text, 0));
        found.sort(Comparator.comparingLong(Finding::secondsOver).reversed());

        long lateBy = Math.max(0, Duration.between(o.promisedAt(), expectedAt).toSeconds());
        if (lateBy > 0 && found.isEmpty()) found.add(new Finding(Reason.SMALL_DELAYS, Reason.SMALL_DELAYS.text, lateBy));
        return new Report(lateBy > 0, lateBy, found.isEmpty() ? null : found.getFirst().reason(), List.copyOf(found));
    }

    private static void step(List<Finding> found, Reason reason, Instant start, Instant end, long limit, Instant now) {
        if (start == null) return;
        long over = Duration.between(start, end == null ? now : end).toSeconds() - limit;
        if (over > 0) found.add(new Finding(reason, reason.text, over));
    }
}
