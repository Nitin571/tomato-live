package com.tomato.live.payment;

import com.tomato.live.common.ApiException;
import com.tomato.live.common.Hashes;
import com.tomato.live.config.TomatoProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.springframework.stereotype.Component;

/** Signs and checks "X-Signature: t=<unix seconds>,v1=<hex HMAC of 't.body'>". */
@Component
class WebhookSignature {
    private final TomatoProperties.Payment props;

    WebhookSignature(TomatoProperties props) {
        this.props = props.payment();
    }

    String sign(byte[] body, long timestamp) {
        return "t=" + timestamp + ",v1=" + HexFormat.of().formatHex(hmac(String.valueOf(timestamp), body));
    }

    void verify(String header, byte[] rawBody) {
        if (header == null || header.isBlank()) throw ApiException.unauthorized("SIGNATURE_MISSING", "X-Signature header is required");
        String t = null;
        List<byte[]> signatures = new ArrayList<>();
        long time;
        try {
            for (String part : header.split(",")) {
                String[] kv = part.trim().split("=", 2);
                if (kv.length != 2) continue;
                if (kv[0].equals("t")) t = kv[1];
                if (kv[0].equals("v1")) signatures.add(HexFormat.of().parseHex(kv[1]));
            }
            time = Long.parseLong(t);
        } catch (IllegalArgumentException e) {
            throw invalid();
        }
        byte[] expected = hmac(t, rawBody);
        // MessageDigest.isEqual takes the same time for any input, so an attacker cannot guess byte by byte
        if (signatures.stream().noneMatch(s -> MessageDigest.isEqual(expected, s))) throw invalid();
        long now = Instant.now().getEpochSecond();
        // Checked after the signature, so the time itself is trusted. Old captured requests stop here.
        if (time < now - props.tolerance().toSeconds() || time > now + props.tolerance().toSeconds())
            throw ApiException.unauthorized("SIGNATURE_EXPIRED", "The webhook timestamp is too old or too far in the future");
    }

    private static ApiException invalid() {
        return ApiException.unauthorized("SIGNATURE_INVALID", "The webhook signature does not match");
    }

    private byte[] hmac(String t, byte[] body) {
        return Hashes.hmacSha256(props.webhookSecret().getBytes(StandardCharsets.UTF_8), (t + ".").getBytes(StandardCharsets.UTF_8), body);
    }
}
