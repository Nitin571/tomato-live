package com.tomato.live.dispatch;

import com.tomato.live.common.AfterCommit;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The queue between the API and the dispatch worker, kept in a Postgres table.
 * Why not Redis or Kafka: "order is READY" and "job exists" are saved in the same transaction,
 * so a crash can never leave a READY order that nobody is dispatching.
 */
@Component
public class DispatchQueue {
    /** If a worker dies while holding a job, the job becomes visible again after this long. */
    private static final String VISIBILITY = "15 seconds";

    private final JdbcClient db;
    private final Semaphore bell = new Semaphore(0);

    DispatchQueue(JdbcClient db) {
        this.db = db;
    }

    public void enqueue(UUID orderId) {
        db.sql("INSERT INTO dispatch_jobs (order_id) VALUES (?) ON CONFLICT (order_id) DO UPDATE SET run_at = now()").param(orderId).update();
        AfterCommit.run(bell::release);
    }

    /**
     * Takes due jobs, longest-waiting order first. SKIP LOCKED makes each worker skip rows another worker is taking,
     * so many workers (and many servers) can pull from the queue without waiting for each other.
     * ARRAY(...) matters: with a plain IN (...) Postgres may run the inner query once per row and take far more than max.
     */
    List<UUID> claim(int max) {
        return db.sql("UPDATE dispatch_jobs SET run_at = now() + interval '" + VISIBILITY + "' WHERE order_id = ANY(ARRAY("
                        + "SELECT order_id FROM dispatch_jobs WHERE run_at <= now() ORDER BY enqueued_at LIMIT ? FOR UPDATE SKIP LOCKED)) RETURNING order_id")
                .param(max).query(UUID.class).list();
    }

    void runAgainIn(UUID orderId, Duration delay) {
        db.sql("UPDATE dispatch_jobs SET run_at = clock_timestamp() + ? * interval '1 millisecond' WHERE order_id = ?")
                .params(delay.toMillis(), orderId).update();
        if (delay.isZero()) AfterCommit.run(bell::release);
    }

    public void remove(UUID orderId) {
        db.sql("DELETE FROM dispatch_jobs WHERE order_id = ?").param(orderId).update();
    }

    public boolean hasWork() {
        return db.sql("SELECT EXISTS (SELECT 1 FROM dispatch_jobs)").query(Boolean.class).single();
    }

    /** Waits for new work: wakes at once when this server queues a job, otherwise polls. */
    void awaitWork(Duration max) throws InterruptedException {
        bell.tryAcquire(max.toMillis(), TimeUnit.MILLISECONDS);
        bell.drainPermits();
    }
}
