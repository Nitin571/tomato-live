package com.tomato.live.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Every setting under "tomato:" in application.yml. */
@ConfigurationProperties("tomato")
public record TomatoProperties(
        String jwtSecret, Duration jwtTtl, boolean evalHooksEnabled, String adminEmail, String adminPassword,
        Demo demo, Serverless serverless, Payment payment, Rider rider, Dispatch dispatch, RateLimit rateLimit, Support support) {

    public record Demo(boolean enabled, String password) {}

    public record Serverless(boolean enabled, String publicUrl, Duration maxRequest) {}

    public record Payment(String webhookSecret, Duration tolerance, boolean mockEnabled) {}

    public record Rider(Duration offlineAfter) {}

    public record Dispatch(Duration offerTtl, int workers, Duration poll, Duration retryDelay, Duration reofferDelay,
                           Duration lostAfter, Duration askAgainAfter, double radiusM, double radiusStepM, double maxRadiusM, double batchBonusM) {}

    public record RateLimit(boolean enabled, int per10s, int loginPerMinute, int supportPerMinute) {}

    public record Support(String anthropicApiKey, String model, String baseUrl,
                          String geminiApiKey, String geminiModel, String geminiBaseUrl) {}
}
