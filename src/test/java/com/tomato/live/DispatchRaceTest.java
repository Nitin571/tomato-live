package com.tomato.live;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.tomato.live.dispatch.DispatchService;
import com.tomato.live.dispatch.SurgeService;
import com.tomato.live.rider.LocationStore;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;

class DispatchRaceTest extends ApiTest {
    @Autowired SurgeService surge;
    @Autowired DispatchService dispatch;
    @Autowired StringRedisTemplate redis;

    /** 80 orders become READY together, 30 riders grab everything they can, each accept is sent 3 times at once. */
    @Test
    void stormOfOrdersNeverDoubleAssignsOrOverloads() throws Exception {
        World w = world(30, 2);
        for (Actor r : w.riders()) ping(r, w.lat() + Math.random() / 100, w.lng() + Math.random() / 100);
        List<String> orders = new ArrayList<>();
        for (int i = 0; i < 80; i++) orders.add(acceptedOrder(w));

        var maxLoad = new AtomicInteger();
        var checks = new AtomicInteger();
        var watching = new AtomicBoolean(true);
        var watcher = Thread.ofVirtual().start(() -> {
            while (watching.get()) {
                maxLoad.accumulateAndGet(heaviestLoad(w), Math::max);
                checks.incrementAndGet();
            }
        });
        var riders = w.riders().stream().map(r -> Thread.ofVirtual().start(() -> ride(r, w))).toList();
        together(orders.stream().<Callable<Res>>map(id -> () -> status(id, w.restaurant(), "READY")).toList());

        long end = System.currentTimeMillis() + 60_000;
        while (count("status = 'DELIVERED'", w) < 80 && System.currentTimeMillis() < end) Thread.sleep(200);
        riders.forEach(Thread::interrupt);
        watching.set(false);
        watcher.join();

        assertThat(checks.get()).as("the watcher really ran").isGreaterThan(10);
        assertThat(maxLoad.get()).as("most orders one rider ever held").isBetween(1, 2);
        assertThat(count("status = 'DELIVERED'", w)).isEqualTo(80);
        assertThat(db.sql("SELECT count(*) FROM offers f JOIN orders o ON o.id = f.order_id WHERE o.restaurant_id = ?::uuid AND f.status = 'ACCEPTED'")
                .param(w.restaurant().id()).query(Integer.class).single()).isEqualTo(80);
        assertThat(db.sql("SELECT count(*) FROM orders o JOIN offers f ON f.order_id = o.id AND f.status = 'ACCEPTED' WHERE o.restaurant_id = ?::uuid AND f.rider_id <> o.rider_id")
                .param(w.restaurant().id()).query(Integer.class).single()).isZero();
        assertThat(db.sql("SELECT coalesce(sum(active_load + reserved_load), 0) FROM riders WHERE id IN (SELECT rider_id FROM orders WHERE restaurant_id = ?::uuid)")
                .param(w.restaurant().id()).query(Integer.class).single()).as("all slots given back").isZero();
    }

    private void ride(Actor r, World w) {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                for (JsonNode o : get("/api/riders/" + r.id() + "/offers", r.token()).body().get("offers")) {
                    String offer = o.get("offer_id").asText(), order = o.get("order_id").asText();
                    List<Res> res = together(IntStream.range(0, 3).<Callable<Res>>mapToObj(i -> () -> accept(r, offer)).toList());
                    if (res.getFirst().status() != 200) continue;
                    status(order, r, "PICKED_UP");
                    status(order, r, "DELIVERED");
                }
                Thread.sleep(30);
            }
        } catch (Exception stop) { /* test is over */ }
    }

    private int count(String where, World w) {
        return db.sql("SELECT count(*) FROM orders WHERE restaurant_id = ?::uuid AND " + where).param(w.restaurant().id()).query(Integer.class).single();
    }

    private int heaviestLoad(World w) {
        return db.sql("SELECT coalesce(max(n), 0) FROM (SELECT count(*) AS n FROM orders WHERE restaurant_id = ?::uuid AND status IN ('READY','PICKED_UP') AND rider_id IS NOT NULL GROUP BY rider_id) x")
                .param(w.restaurant().id()).query(Integer.class).single();
    }

    @Test
    void manyWorkersOnOneOrderMakeOneOffer() throws Exception {
        World w = world(10, 2);
        String id = readyOrder(w);
        together(IntStream.range(0, 32).<Callable<Object>>mapToObj(i -> () -> {
            dispatch.process(UUID.fromString(id));
            return "ok";
        }).toList());
        assertThat(db.sql("SELECT count(*) FROM offers WHERE order_id = ?::uuid AND status = 'PENDING'").param(id).query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void capacityIsNeverExceeded() throws Exception {
        World w = world(1, 2);
        Actor rider = w.riders().getFirst();
        ping(rider, w.lat(), w.lng());
        for (int i = 0; i < 3; i++) readyOrder(w);
        eventually(() -> offerCount(rider) == 2);
        for (JsonNode o : get("/api/riders/" + rider.id() + "/offers", rider.token()).body().get("offers"))
            assertThat(accept(rider, o.get("offer_id").asText()).status()).isEqualTo(200);
        Thread.sleep(1500);
        assertThat(offerCount(rider)).as("the third order waits").isZero();
    }

    private int offerCount(Actor rider) {
        try {
            return get("/api/riders/" + rider.id() + "/offers", rider.token()).body().get("offers").size();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void nearestFirstThenNextAfterTimeoutAndLateAcceptFails() throws Exception {
        World w = world(3, 2);
        Actor near = w.riders().get(0), mid = w.riders().get(1), tooFar = w.riders().get(2);
        ping(near, w.lat(), w.lng());
        ping(mid, w.lat() + 0.03, w.lng());
        ping(tooFar, w.lat() + 0.5, w.lng());

        String id = readyOrder(w);
        String first = waitForOffer(near, id);
        assertThat(offer(mid, id)).as("one offer at a time").isNull();
        assertThat(accept(mid, first).status()).as("not your offer").isEqualTo(403);

        String second = waitForOffer(mid, id);                         // nobody answered: it moved on
        Res late = accept(near, first);
        assertThat(late.status()).isEqualTo(409);
        assertThat(late.body().at("/error/code").asText()).isEqualTo("OFFER_EXPIRED");

        assertThat(accept(mid, second).status()).isEqualTo(200);
        assertThat(accept(mid, second).body().get("already_accepted").asBoolean()).as("retry is safe").isTrue();
        assertThat(get("/api/orders/" + id, w.customer().token()).body().get("rider_id").asText()).isEqualTo(mid.id());
        assertThat(status(id, near, "PICKED_UP").status()).isEqualTo(403);
        assertThat(offer(tooFar, id)).isNull();
    }

    @Test
    void aRiderWhoSaidNoIsAskedAgainWhenNobodyElseCanTakeIt() throws Exception {
        World w = world(1, 1);
        Actor only = w.riders().get(0);
        ping(only, w.lat(), w.lng());
        String id = readyOrder(w);
        String first = waitForOffer(only, id);
        assertThat(post("/api/riders/" + only.id() + "/offers/" + first + "/reject", only.token(), null).status()).isEqualTo(200);
        Thread.sleep(700);
        assertThat(get("/api/riders/" + only.id() + "/offers", only.token()).body().toString()).as("not asked again at once").doesNotContain(id);

        String second = waitForOffer(only, id);
        assertThat(second).isNotEqualTo(first);
        assertThat(accept(only, second).status()).isEqualTo(200);
        assertThat(status(id, only, "PICKED_UP").status()).isEqualTo(200);
    }

    @Test
    void rejectMovesOnAtOnceAndCancelClosesTheOffer() throws Exception {
        World w = world(2, 1);
        Actor a = w.riders().get(0), b = w.riders().get(1);
        ping(a, w.lat(), w.lng());
        ping(b, w.lat() + 0.02, w.lng());
        String id = readyOrder(w);
        String offer = waitForOffer(a, id);
        assertThat(post("/api/riders/" + a.id() + "/offers/" + offer + "/reject", a.token(), null).status()).isEqualTo(200);
        String next = waitForOffer(b, id);
        assertThat(status(id, w.restaurant(), "CANCELLED").status()).isEqualTo(200);
        assertThat(accept(b, next).status()).isEqualTo(409);
        assertThat(get("/api/riders/" + b.id(), b.token()).body().get("reserved_load").asInt()).isZero();
    }

    @Test
    void aRiderWhoVanishesAfterAcceptingIsReplaced() throws Exception {
        World w = world(2, 1);
        Actor gone = w.riders().get(0), next = w.riders().get(1);
        ping(gone, w.lat(), w.lng());
        ping(next, w.lat() + 0.02, w.lng());
        String id = readyOrder(w);
        assertThat(accept(gone, waitForOffer(gone, id)).status()).isEqualTo(200);
        Thread.sleep(1600);
        assertThat(riderOf(id, w)).as("an online rider keeps the order").isEqualTo(gone.id());

        silence(gone);
        String offer = waitForOffer(next, id);
        assertThat(accept(next, offer).status()).isEqualTo(200);
        assertThat(riderOf(id, w)).isEqualTo(next.id());
        assertThat(status(id, gone, "PICKED_UP").status()).as("no longer his order").isEqualTo(403);
        assertThat(get("/api/riders/" + gone.id(), gone.token()).body().get("active_load").asInt()).as("slot given back").isZero();

        assertThat(status(id, next, "PICKED_UP").status()).isEqualTo(200);
        silence(next);
        Thread.sleep(1600);
        assertThat(riderOf(id, w)).as("picked-up food stays with its rider").isEqualTo(next.id());
    }

    private String riderOf(String order, World w) throws Exception {
        return get("/api/orders/" + order, w.customer().token()).body().get("rider_id").asText();
    }

    private void silence(Actor rider) {
        redis.opsForZSet().add(LocationStore.SEEN, rider.id(), System.currentTimeMillis() - 61_000);
    }

    @Test
    void silentRidersGoOfflineAndGetNoOffers() throws Exception {
        World w = world(1, 2);
        Actor rider = w.riders().getFirst();
        ping(rider, w.lat(), w.lng());
        assertThat(get("/api/riders/" + rider.id(), rider.token()).body().get("online").asBoolean()).isTrue();

        redis.opsForZSet().add(LocationStore.SEEN, rider.id(), System.currentTimeMillis() - 61_000);    // pretend: last ping 61 s ago
        assertThat(get("/api/riders/" + rider.id(), rider.token()).body().get("online").asBoolean()).isFalse();
        String id = readyOrder(w);
        Thread.sleep(1000);
        assertThat(offer(rider, id)).isNull();

        ping(rider, w.lat(), w.lng());                                 // back online: the waiting order finds them
        waitForOffer(rider, id);
    }

    @Test
    void secondOrderForTheSameAreaIsBatched() throws Exception {
        World w = world(2, 2);
        Actor busy = w.riders().get(0), idle = w.riders().get(1);
        double[] shop = db.sql("SELECT lat, lng FROM restaurants WHERE id = ?::uuid").param(w.restaurant().id())
                .query((rs, n) -> new double[]{rs.getDouble(1), rs.getDouble(2)}).single();
        ping(busy, shop[0] + 0.001, shop[1]);
        ping(idle, shop[0] + 0.05, shop[1]);
        String first = readyOrder(w);
        accept(busy, waitForOffer(busy, first));
        ping(busy, shop[0] + 0.005, shop[1]);                          // about 550 m away
        ping(idle, shop[0] + 0.003, shop[1]);                          // about 330 m away: nearer, but has no order here
        waitForOffer(busy, readyOrder(w));
    }

    @Test
    void moreWaitingOrdersThanFreeRidersIsASurge() throws Exception {
        redis.delete(List.of(LocationStore.GEO, LocationStore.SEEN, LocationStore.SEEDED));      // riders of earlier tests go home
        World w = world(1, 1);
        ping(w.riders().get(0), w.lat() + 1, w.lng());        // online with one free slot, but about 110 km away
        List<String> waiting = new ArrayList<>();
        for (int i = 0; i < 4; i++) waiting.add(readyOrder(w));
        Thread.sleep(2100);                                   // the level is recalculated every 2 seconds
        assertThat(surge.current().level()).isEqualTo(SurgeService.Level.SURGE);

        for (String id : waiting) assertThat(status(id, w.restaurant(), "CANCELLED").status()).isEqualTo(200);
    }
}
