package com.tomato.live.dispatch;

import com.tomato.live.config.TomatoProperties;
import com.tomato.live.rider.LocationStore;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * A rider can accept an order and then disappear: dead phone, accident, closed app.
 * Every 5 seconds this looks for food that is still in the kitchen, was accepted a while ago (lost-after),
 * and whose rider is offline. Those orders go back into the queue and the next rider is asked.
 * Once the food is picked up it is with the rider, so then a person has to decide.
 */
@Component
class LostRiders {
    private record Waiting(UUID id, UUID riderId) {}

    private final JdbcClient db;
    private final LocationStore locations;
    private final DispatchService dispatch;
    private final long lostAfterMs;

    LostRiders(JdbcClient db, LocationStore locations, DispatchService dispatch, TomatoProperties props) {
        this.db = db;
        this.locations = locations;
        this.dispatch = dispatch;
        this.lostAfterMs = props.dispatch().lostAfter().toMillis();
    }

    @Scheduled(fixedDelayString = "${tomato.dispatch.lost-check:5s}")
    void check() {
        db.sql("""
                        SELECT id, rider_id FROM orders WHERE status = 'READY' AND rider_id IS NOT NULL
                          AND assigned_at < now() - ? * interval '1 millisecond'""")
                .param(lostAfterMs).query(Waiting.class).list().stream()
                .filter(o -> !locations.isOnline(o.riderId()))
                .forEach(o -> dispatch.replaceRider(o.id(), o.riderId()));
    }
}
