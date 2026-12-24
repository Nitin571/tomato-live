package com.tomato.live.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.common.ErrorBody;
import com.tomato.live.config.TomatoProperties;
import com.tomato.live.serverless.KeepAwake;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Bonus: rate limiting. Counts requests per user (or per IP before login) in a fixed time window.
 * Normal users never reach a tenth of the limit, so up to there each server counts in memory. Above it the shared
 * counter in Redis takes over, so the limit also holds across servers. This saves one Redis call on almost every request.
 */
@Component
class RateLimitFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);
    private static final RedisScript<Long> COUNT = new DefaultRedisScript<>("""
            local n = redis.call('INCR', KEYS[1])
            if n == 1 then redis.call('EXPIRE', KEYS[1], ARGV[1]) end
            return n""", Long.class);

    private final Map<String, AtomicInteger> local = new ConcurrentHashMap<>();
    private volatile long localSlot;
    private final StringRedisTemplate redis;
    private final TomatoProperties.RateLimit limits;
    private final ObjectMapper json;

    RateLimitFilter(StringRedisTemplate redis, TomatoProperties props, ObjectMapper json) {
        this.redis = redis;
        this.limits = props.rateLimit();
        this.json = json;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        // The webhook is protected by its signature, and dropping real payments would hurt.
        String path = req.getRequestURI();
        return !limits.enabled() || !path.startsWith("/api/") || path.equals("/api/payments/webhook") || path.equals(KeepAwake.PATH);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String who = auth != null && auth.isAuthenticated() ? auth.getName() : req.getRemoteAddr();
        String path = req.getRequestURI();

        String bucket = "all";
        int limit = limits.per10s(), window = 10;
        if (path.startsWith("/api/auth/")) { bucket = "auth"; limit = limits.loginPerMinute(); window = 60; }
        else if (path.startsWith("/api/support/")) { bucket = "support"; limit = limits.supportPerMinute(); window = 60; }

        long slot = System.currentTimeMillis() / 1000 / window;
        String key = "rl:" + bucket + ":" + who + ":" + slot;
        long used = countLocally(key);
        try {
            if (used > limit / 10) used = limit / 10 + redis.execute(COUNT, List.of(key), String.valueOf(window + 1));
        } catch (RuntimeException e) {
            log.warn("Rate limiter skipped, Redis problem: {}", e.getMessage());   // better slow than closed
        }
        if (used > limit) {
            res.setStatus(429);
            res.setHeader("Retry-After", String.valueOf(window));
            res.setContentType(MediaType.APPLICATION_JSON_VALUE);
            json.writeValue(res.getOutputStream(), ErrorBody.of("RATE_LIMITED", "Too many requests, slow down", List.of()));
            return;
        }
        chain.doFilter(req, res);
    }

    private int countLocally(String key) {
        long minute = System.currentTimeMillis() / 60_000;
        if (minute != localSlot) {         // forget old windows; a reset in the middle of one is harmless
            localSlot = minute;
            local.clear();
        }
        return local.computeIfAbsent(key, k -> new AtomicInteger()).incrementAndGet();
    }

    @Configuration
    static class Registration {
        /** Spring Boot would also run this filter outside the security chain (before login is known). Stop that. */
        @Bean
        FilterRegistrationBean<RateLimitFilter> noDoubleRun(RateLimitFilter filter) {
            var bean = new FilterRegistrationBean<>(filter);
            bean.setEnabled(false);
            return bean;
        }
    }
}
