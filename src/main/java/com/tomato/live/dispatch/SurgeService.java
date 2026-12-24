package com.tomato.live.dispatch;

import com.tomato.live.rider.LocationStore;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Bonus: surge-aware assignment. Compares orders waiting for a rider with free rider slots.
 * In a surge the search starts wider and sharing one trip between two orders is favoured more.
 */
@Service
public class SurgeService {
    public enum Level { NORMAL, BUSY, SURGE }
    public record Surge(Level level, int waitingOrders, int freeSlots, int onlineRiders) {}

    private final JdbcClient db;
    private final LocationStore locations;
    private volatile Surge last;
    private volatile long readAt;

    SurgeService(JdbcClient db, LocationStore locations) {
        this.db = db;
        this.locations = locations;
    }

    /** Recalculated at most every 2 seconds: it guides decisions, it does not need to be exact. */
    public Surge current() {
        Surge s = last;
        if (s != null && System.nanoTime() - readAt < 2_000_000_000L) return s;
        UUID[] online = locations.online().toArray(UUID[]::new);
        int waiting = db.sql("SELECT count(*) FROM dispatch_jobs j WHERE NOT EXISTS (SELECT 1 FROM offers f WHERE f.order_id = j.order_id AND f.status = 'PENDING')")
                .query(Integer.class).single();
        int free = db.sql("SELECT coalesce(sum(capacity - active_load - reserved_load), 0) FROM riders WHERE id = ANY(?)")
                .param(online).query(Integer.class).single();
        Level level = waiting < 3 || waiting <= free ? Level.NORMAL : waiting <= 2 * free ? Level.BUSY : Level.SURGE;
        readAt = System.nanoTime();
        return last = new Surge(level, waiting, free, online.length);
    }
}
