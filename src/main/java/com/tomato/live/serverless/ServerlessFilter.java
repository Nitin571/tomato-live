package com.tomato.live.serverless;

import com.tomato.live.config.TomatoProperties;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Two chores around each request on a host that freezes the app: repair connections after a freeze, and KeepAwake. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
class ServerlessFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(ServerlessFilter.class);
    private static final long FROZEN_MS = 20_000;

    private final KeepAwake keepAwake;
    private final TomatoProperties.Serverless props;
    private final HikariDataSource database;
    private final LettuceConnectionFactory redis;
    private final RedisMessageListenerContainer listener;
    private final AtomicLong lastTick = new AtomicLong(System.currentTimeMillis());

    ServerlessFilter(KeepAwake keepAwake, TomatoProperties props, HikariDataSource database, LettuceConnectionFactory redis,
                     RedisMessageListenerContainer listener) {
        this.keepAwake = keepAwake;
        this.props = props.serverless();
        this.database = database;
        this.redis = redis;
        this.listener = listener;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        return !props.enabled() || !req.getRequestURI().startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        tick();
        chain.doFilter(req, res);
        if (req.isAsyncStarted() || req.getRequestURI().equals(KeepAwake.PATH)) return;
        keepAwake.check(req.getMethod().equals("GET") || req.getRequestURI().endsWith("/location"));
    }

    /** Runs every second, except while frozen. A large gap between two ticks therefore means: we were frozen. */
    @Scheduled(fixedRate = 1000)
    void tick() {
        if (!props.enabled()) return;
        long now = System.currentTimeMillis(), gap = now - lastTick.getAndSet(now);
        if (gap < FROZEN_MS) return;
        log.info("Awake again after {} s, renewing connections", gap / 1000);
        // The other side has probably dropped these connections in the meantime.
        if (database.getHikariPoolMXBean() != null) database.getHikariPoolMXBean().softEvictConnections();
        redis.resetConnection();
        Thread.startVirtualThread(() -> {
            listener.stop();
            listener.start();
        });
    }
}
