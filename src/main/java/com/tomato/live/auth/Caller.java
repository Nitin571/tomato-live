package com.tomato.live.auth;

import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

/** Who is making this request, read from the verified token (no database lookup needed). */
public record Caller(UUID id, Role role) {
    public static Caller of(Jwt jwt) {
        return new Caller(UUID.fromString(jwt.getSubject()), Role.valueOf(jwt.getClaimAsString("role")));
    }

    public boolean is(Role r) {
        return role == r;
    }
}
