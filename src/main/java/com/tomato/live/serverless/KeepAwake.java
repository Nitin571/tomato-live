package com.tomato.live.serverless;

import com.tomato.live.common.ApiException;
import com.tomato.live.common.Hashes;
import com.tomato.live.config.TomatoProperties;
import com.tomato.live.dispatch.DispatchQueue;
import com.tomato.live.rider.LocationStore;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import javax.crypto.SecretKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Vercel freezes the whole app, dispatch worker included, whenever no request is running.
 *
 * So while there is dispatch work, the app holds one request to itself open. That request does no dispatching;
 * it only stops the freeze, and the worker keeps pulling from the queue as usual. It ends as soon as the queue is
 * empty or no rider is online (then there is nobody to offer to), so an idle app sleeps and uses no quota.
 * On a normal server this class does nothing.
 */
@RestController
public class KeepAwake {
    public static final String PATH = "/api/internal/keep-awake";
    private static final Logger log = LoggerFactory.getLogger(KeepAwake.class);

    private final DispatchQueue queue;
    private final LocationStore locations;
    private final TomatoProperties.Serverless props;
    private final URI self;
    private final String token;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final AtomicInteger open = new AtomicInteger();
    private final AtomicLong nextCheck = new AtomicLong();

    KeepAwake(DispatchQueue queue, LocationStore locations, TomatoProperties props, SecretKey jwtKey) {
        this.queue = queue;
        this.locations = locations;
        this.props = props.serverless();
        this.token = HexFormat.of().formatHex(Hashes.hmacSha256(jwtKey.getEncoded(), "keep-awake".getBytes()));
        String url = this.props.publicUrl();
        this.self = url == null || url.isBlank() ? null : URI.create((url.startsWith("http") ? url : "https://" + url).replaceAll("/$", "") + PATH);
        if (this.props.enabled() && self == null)
            log.warn("PUBLIC_URL is not set: offers may be slow while no request is running");
    }

    private boolean needed() {
        return queue.hasWork() && !locations.online().isEmpty();
    }

    /**
     * Called at the end of every API request, before its answer is finished. Changes always look, because they can
     * create work and may be the last request for a while. Frequent requests (reads, locations) look once a second.
     */
    void check(boolean frequent) {
        if (!props.enabled() || self == null || open.get() > 0) return;
        long now = System.currentTimeMillis(), due = nextCheck.getAndUpdate(t -> now < t ? t : now + 1000);
        if (frequent && now < due) return;
        try {
            if (needed() && open.compareAndSet(0, 1)) openRequest();
        } catch (RuntimeException e) {
            log.warn("Keep-awake check failed: {}", e.getMessage());
        }
    }

    /** Returns once the request is really open, so the request that called this may end. */
    private void openRequest() {
        HttpRequest req = HttpRequest.newBuilder(self).header("X-Keep-Awake", token).POST(HttpRequest.BodyPublishers.noBody()).build();
        var call = http.sendAsync(req, HttpResponse.BodyHandlers.ofInputStream());
        call.whenComplete((res, error) -> Thread.startVirtualThread(() -> {
            try {
                if (error != null) log.warn("Keep-awake request failed: {}", error.toString());
                else if (res.statusCode() != 200) log.warn("Keep-awake request got {}", res.statusCode());
                else res.body().transferTo(OutputStream.nullOutputStream());     // stays here until it ends
            } catch (IOException e) {
                log.debug("Keep-awake request ended early", e);
            } finally {
                open.decrementAndGet();
            }
        }));
        try {
            call.get(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException e) {
            log.debug("Keep-awake request is not open yet");
        }
    }

    @Hidden
    @PostMapping(PATH)
    void hold(@RequestHeader(value = "X-Keep-Awake", defaultValue = "") String given, HttpServletResponse res) throws IOException, InterruptedException {
        if (!MessageDigest.isEqual(given.getBytes(), token.getBytes())) throw ApiException.forbidden("Internal use only");
        res.setContentType("text/plain");
        res.getOutputStream().write('.');
        res.flushBuffer();
        long end = System.currentTimeMillis() + props.maxRequest().toMillis();
        int idle = 0;
        // Two quiet looks in a row, so a queue that is empty for a moment does not end it.
        while (idle < 2 && System.currentTimeMillis() < end) {
            Thread.sleep(1000);
            idle = needed() ? 0 : idle + 1;
            res.getOutputStream().write('.');
            res.flushBuffer();
        }
        if (idle < 2) {                 // time is up but there is still work: hand over before this one ends
            open.incrementAndGet();
            openRequest();
        }
    }
}
