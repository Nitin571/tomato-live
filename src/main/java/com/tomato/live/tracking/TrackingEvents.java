package com.tomato.live.tracking;

import com.tomato.live.common.AfterCommit;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/** Tells every app server that something changed. Redis pub/sub is the messenger between them. */
@Component
public class TrackingEvents {
    public static final String ORDER_CHANNEL = "tracking:order", LOCATION_CHANNEL = "tracking:location";

    private final StringRedisTemplate redis;

    TrackingEvents(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public void orderChanged(UUID orderId) {
        AfterCommit.run(() -> {
            try {
                redis.convertAndSend(ORDER_CHANNEL, orderId.toString());
            } catch (RuntimeException e) {
                // The order itself is already saved. Open streams re-read it every 15 seconds anyway.
                LoggerFactory.getLogger(getClass()).warn("Could not announce change of order {}: {}", orderId, e.getMessage());
            }
        });
    }
}
