package com.tomato.live.rider;

import com.tomato.live.common.Geo;
import com.tomato.live.config.TomatoProperties;
import com.tomato.live.tracking.TrackingEvents;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Where riders are right now. Lives only in Redis: a ping never touches Postgres.
 *
 * riders:geo    GEO set, rider -> position (answers "who is nearest?")
 * riders:seen   sorted set, rider -> time of last ping (answers "who went silent?")
 * riders:seeded riders placed by the test hook who have not sent a real ping yet
 *
 * Each operation is one Lua script: one network trip, and nothing else can run in the middle of it.
 * All times come from the Redis clock, so app servers with slightly different clocks still agree.
 */
@Component
public class LocationStore {
    public static final String GEO = "riders:geo", SEEN = "riders:seen", SEEDED = "riders:seeded";
    private static final List<String> KEYS = List.of(GEO, SEEN, SEEDED);

    private static final String NOW = "local t = redis.call('TIME')\nlocal now = t[1] * 1000 + math.floor(t[2] / 1000)\n";

    private static final RedisScript<Long> PING = new DefaultRedisScript<>(NOW + """
            redis.call('GEOADD', KEYS[1], ARGV[2], ARGV[3], ARGV[1])
            redis.call('ZADD', KEYS[2], now, ARGV[1])
            if ARGV[4] == 'seed' then redis.call('SADD', KEYS[3], ARGV[1])
            else
              redis.call('SREM', KEYS[3], ARGV[1])
              redis.call('PUBLISH', ARGV[5], ARGV[1] .. ',' .. ARGV[3] .. ',' .. ARGV[2])
            end
            return now""", Long.class);

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> NEAREST = new DefaultRedisScript<>(NOW + """
            local found = redis.call('GEOSEARCH', KEYS[1], 'FROMLONLAT', ARGV[1], ARGV[2], 'BYRADIUS', ARGV[3], 'm',
                                     'ASC', 'COUNT', ARGV[4], 'WITHDIST')
            local out, ids = {}, {}
            if #found == 0 then return out end
            for i, f in ipairs(found) do ids[i] = f[1] end
            local seen = redis.call('ZMSCORE', KEYS[2], unpack(ids))
            local seeded = redis.call('SMISMEMBER', KEYS[3], unpack(ids))
            for i, f in ipairs(found) do
              if seen[i] and tonumber(seen[i]) >= now - ARGV[5] then
                out[#out + 1] = f[1] .. ',' .. f[2] .. ',' .. seeded[i]
              end
            end
            return out""", List.class);

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> SWEEP = new DefaultRedisScript<>(NOW + """
            local gone = redis.call('ZRANGEBYSCORE', KEYS[2], '-inf', '(' .. (now - ARGV[1]), 'LIMIT', 0, 500)
            if #gone > 0 then
              redis.call('ZREM', KEYS[1], unpack(gone))
              redis.call('ZREM', KEYS[2], unpack(gone))
              redis.call('SREM', KEYS[3], unpack(gone))
            end
            return gone""", List.class);

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> ONLINE = new DefaultRedisScript<>(NOW
            + "return redis.call('ZRANGEBYSCORE', KEYS[2], now - ARGV[1], '+inf')", List.class);

    private static final RedisScript<Long> SEEN_AT = new DefaultRedisScript<>(NOW + """
            local seen = redis.call('ZSCORE', KEYS[2], ARGV[1])
            if not seen then return -1 end
            return now - seen""", Long.class);

    /** seeded = placed by the test hook, no real ping yet; dispatch uses these only as a last choice. */
    public record Nearby(UUID riderId, double metres, boolean seeded) {}

    private final StringRedisTemplate redis;
    private final long offlineMs;

    LocationStore(StringRedisTemplate redis, TomatoProperties props) {
        this.redis = redis;
        this.offlineMs = props.rider().offlineAfter().toMillis();
    }

    public Instant ping(UUID rider, Geo.Point p) {
        return write(rider, p, "ping");
    }

    public void seed(UUID rider, Geo.Point p) {
        write(rider, p, "seed");
    }

    private Instant write(UUID rider, Geo.Point p, String kind) {
        return Instant.ofEpochMilli(redis.execute(PING, KEYS, rider.toString(), p.lng().toString(), p.lat().toString(),
                kind, TrackingEvents.LOCATION_CHANNEL));
    }

    /** Online riders within the radius, nearest first. Silent riders are skipped even before the sweeper removes them. */
    @SuppressWarnings("unchecked")
    public List<Nearby> nearest(Geo.Point from, double radiusM, int limit) {
        List<String> rows = redis.execute(NEAREST, KEYS, from.lng().toString(), from.lat().toString(),
                String.valueOf(radiusM), String.valueOf(limit), String.valueOf(offlineMs));
        List<Nearby> out = new ArrayList<>(rows.size());
        for (String row : rows) {
            String[] f = row.split(",");
            out.add(new Nearby(UUID.fromString(f[0]), Double.parseDouble(f[1]), f[2].equals("1")));
        }
        return out;
    }

    /** Last position, or empty if the rider is offline. */
    public Optional<Geo.Point> find(UUID rider) {
        if (!isOnline(rider)) return Optional.empty();
        List<Point> p = redis.opsForGeo().position(GEO, rider.toString());
        return p == null || p.isEmpty() || p.getFirst() == null ? Optional.empty()
                : Optional.of(new Geo.Point(round(p.getFirst().getY()), round(p.getFirst().getX())));
    }

    public boolean isOnline(UUID rider) {
        long silentMs = redis.execute(SEEN_AT, KEYS, rider.toString());
        return silentMs >= 0 && silentMs <= offlineMs;
    }

    @SuppressWarnings("unchecked")
    public List<UUID> online() {
        List<String> ids = redis.execute(ONLINE, KEYS, String.valueOf(offlineMs));
        return ids.stream().map(UUID::fromString).toList();
    }

    /** Forgets riders who have been silent too long. */
    @Scheduled(fixedDelay = 5000)
    void sweep() {
        while (redis.execute(SWEEP, KEYS, String.valueOf(offlineMs)).size() == 500) { /* more to remove */ }
    }

    private static double round(double v) {
        return Math.round(v * 1e6) / 1e6;
    }
}
