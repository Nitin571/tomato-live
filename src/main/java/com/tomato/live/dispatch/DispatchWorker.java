package com.tomato.live.dispatch;

import com.tomato.live.config.TomatoProperties;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/** Background loop: take due jobs from the queue and process several at a time. Never runs inside an HTTP request. */
@Component
class DispatchWorker implements SmartLifecycle {
    private static final Logger log = LoggerFactory.getLogger(DispatchWorker.class);

    private final DispatchQueue queue;
    private final DispatchService dispatch;
    private final TomatoProperties.Dispatch props;
    private final Semaphore slots;
    private ExecutorService pool;
    private Thread loop;
    private volatile boolean running;

    DispatchWorker(DispatchQueue queue, DispatchService dispatch, TomatoProperties props) {
        this.queue = queue;
        this.dispatch = dispatch;
        this.props = props.dispatch();
        this.slots = new Semaphore(this.props.workers());
    }

    @Override
    public void start() {
        running = true;
        pool = Executors.newFixedThreadPool(props.workers(), Thread.ofPlatform().name("dispatch-", 1).factory());
        loop = Thread.ofPlatform().name("dispatch-loop").start(this::run);
    }

    private void run() {
        while (running) {
            int free = 0;
            try {
                slots.acquire();
                free = 1 + slots.drainPermits();
                List<UUID> jobs = queue.claim(free);
                for (UUID orderId : jobs) {
                    free--;                 // this slot now belongs to the task, which gives it back
                    pool.submit(() -> process(orderId));
                }
                slots.release(free);
                free = 0;
                if (jobs.isEmpty()) queue.awaitWork(props.poll());
            } catch (InterruptedException e) {
                return;
            } catch (Throwable e) {        // whatever happens, this loop must go on: without it no order gets a rider
                if (free > 0) slots.release(free);
                log.error("Dispatch loop problem, trying again", e);
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException stop) {
                    return;
                }
            }
        }
    }

    private void process(UUID orderId) {
        try {
            dispatch.process(orderId);
        } catch (RuntimeException e) {
            log.warn("Dispatch of order {} failed, the queue will hand it out again", orderId, e);
        } finally {
            slots.release();
        }
    }

    @Override
    public void stop() {
        running = false;
        loop.interrupt();
        pool.shutdown();
        try {
            pool.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
