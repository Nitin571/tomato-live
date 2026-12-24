package com.tomato.live.tracking;

import com.tomato.live.common.Geo;
import com.tomato.live.config.TomatoProperties;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.rider.LocationStore;
import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Keeps the open tracking streams and pushes news into them.
 * Each stream has its own cheap (virtual) thread and a small inbox, so one slow phone cannot delay anyone else.
 */
@Component
public class TrackingGateway {
    private static final Logger log = LoggerFactory.getLogger(TrackingGateway.class);
    private static final long IDLE_SECONDS = 10, RELOAD_MS = 15_000;

    /** Every event carries the whole picture, so a client that missed some events is right again after the next one. */
    public record Update(String type, UUID id, UUID orderId, OrderStatus status, UUID riderId, Geo.Point riderLocation,
                         Long etaSeconds, Instant etaAt, boolean late, Instant at) {}

    private sealed interface News {
        record Changed() implements News {}
        record Moved(UUID riderId, Geo.Point to) implements News {}
        record Close() implements News {}
    }

    private static final class Stream {
        final UUID orderId;
        final SseEmitter emitter = new SseEmitter(0L);
        final BlockingQueue<News> inbox = new ArrayBlockingQueue<>(50);
        volatile UUID riderId;

        Stream(UUID orderId) {
            this.orderId = orderId;
        }
    }

    private final Map<UUID, Set<Stream>> byOrder = new ConcurrentHashMap<>();
    private final Map<UUID, Set<Stream>> byRider = new ConcurrentHashMap<>();
    private final OrderRepository orders;
    private final LocationStore locations;
    private final EtaService etas;
    private final long maxStreamMs;

    TrackingGateway(OrderRepository orders, LocationStore locations, EtaService etas, TomatoProperties props) {
        this.orders = orders;
        this.locations = locations;
        this.etas = etas;
        this.maxStreamMs = props.serverless().enabled() ? props.serverless().maxRequest().toMillis() : Long.MAX_VALUE;
    }

    public SseEmitter subscribe(UUID orderId) {
        Stream s = new Stream(orderId);
        // Register before reading the order: a change in between then waits in the inbox instead of being missed.
        add(byOrder, orderId, s);
        Runnable stop = () -> forget(s);
        s.emitter.onCompletion(stop);
        s.emitter.onError(e -> stop.run());
        Thread.ofVirtual().name("track-" + orderId).start(() -> run(s));
        return s.emitter;
    }

    private void run(Stream s) {
        try {
            Order order = load(s);
            Geo.Point rider = order.riderId() == null ? null : locations.find(order.riderId()).orElse(null);
            long openedAt = System.currentTimeMillis(), loadedAt = openedAt;
            send(s, "snapshot", order, rider);
            // Where the host limits request time, end cleanly just before it: EventSource reconnects and gets a new snapshot.
            while (!order.status().isFinal() && System.currentTimeMillis() - openedAt < maxStreamMs) {
                News news = s.inbox.poll(IDLE_SECONDS, TimeUnit.SECONDS);
                if (news instanceof News.Close || !byOrder.getOrDefault(s.orderId, Set.of()).contains(s)) break;
                // Pub/sub can lose a message, so the order is also re-read now and then.
                boolean reload = news instanceof News.Changed || System.currentTimeMillis() - loadedAt > RELOAD_MS;
                OrderStatus before = order.status();
                UUID riderBefore = order.riderId();
                if (reload) {
                    order = load(s);
                    loadedAt = System.currentTimeMillis();
                }
                if (news instanceof News.Moved m && m.riderId().equals(order.riderId())) rider = m.to();
                else if (order.riderId() != null) rider = locations.find(order.riderId()).orElse(null);
                boolean changed = news instanceof News.Changed || before != order.status()
                        || !java.util.Objects.equals(riderBefore, order.riderId());
                // "eta" also keeps the connection alive while nothing happens
                send(s, changed ? "status" : news instanceof News.Moved ? "location" : "eta", order, rider);
            }
            s.emitter.complete();
        } catch (IOException | IllegalStateException e) {
            log.debug("Tracking client for {} left", s.orderId);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            log.warn("Tracking stream for {} failed", s.orderId, e);
            s.emitter.completeWithError(e);
        } finally {
            forget(s);
        }
    }

    private Order load(Stream s) {
        Order o = orders.find(s.orderId).orElseThrow();
        if (o.riderId() != null && !o.riderId().equals(s.riderId)) {
            s.riderId = o.riderId();
            add(byRider, o.riderId(), s);
        }
        return o;
    }

    private void send(Stream s, String type, Order o, Geo.Point rider) throws IOException {
        Instant now = Instant.now();
        EtaService.Eta eta = etas.estimate(o, rider, now);
        Update u = new Update(type, o.id(), o.id(), o.status(), o.riderId(), o.status().isFinal() ? null : rider,
                eta.seconds(), eta.at(), eta.at() != null && eta.at().isAfter(o.promisedAt()), now);
        s.emitter.send(SseEmitter.event().name(type).data(u, MediaType.APPLICATION_JSON));
    }

    private void onOrderChanged(UUID orderId) {
        for (Stream s : byOrder.getOrDefault(orderId, Set.of()))
            while (!s.inbox.offer(new News.Changed())) s.inbox.poll();       // full: drop the oldest, a status must get in
    }

    private void onMoved(UUID riderId, Geo.Point to) {
        for (Stream s : byRider.getOrDefault(riderId, Set.of()))
            if (s.inbox.size() < 20) s.inbox.offer(new News.Moved(riderId, to));    // slow client: skip positions, newer ones follow
    }

    /** On shutdown end all streams, so browsers reconnect to another server. */
    @EventListener(ContextClosedEvent.class)
    void closeAll() {
        byOrder.values().forEach(set -> set.forEach(s -> {
            s.inbox.clear();
            s.inbox.offer(new News.Close());
        }));
    }

    private void forget(Stream s) {
        remove(byOrder, s.orderId, s);
        if (s.riderId != null) remove(byRider, s.riderId, s);
    }

    private static void add(Map<UUID, Set<Stream>> map, UUID key, Stream s) {
        map.compute(key, (k, set) -> {
            if (set == null) set = ConcurrentHashMap.newKeySet();
            set.add(s);
            return set;
        });
    }

    private static void remove(Map<UUID, Set<Stream>> map, UUID key, Stream s) {
        map.computeIfPresent(key, (k, set) -> {
            set.remove(s);
            return set.isEmpty() ? null : set;
        });
    }

    @Configuration
    static class Listeners {
        @Bean
        RedisMessageListenerContainer trackingListener(RedisConnectionFactory redis, TrackingGateway gateway) {
            var container = new RedisMessageListenerContainer();
            container.setConnectionFactory(redis);
            container.addMessageListener((m, p) -> gateway.onOrderChanged(UUID.fromString(new String(m.getBody()))),
                    new ChannelTopic(TrackingEvents.ORDER_CHANNEL));
            container.addMessageListener((m, p) -> {
                String[] f = new String(m.getBody()).split(",");
                gateway.onMoved(UUID.fromString(f[0]), new Geo.Point(Double.valueOf(f[1]), Double.valueOf(f[2])));
            }, new ChannelTopic(TrackingEvents.LOCATION_CHANNEL));
            return container;
        }
    }
}
