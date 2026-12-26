package com.tomato.live.auth;

import com.tomato.live.common.ApiException;
import com.tomato.live.common.Geo;
import com.tomato.live.config.TomatoProperties;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
class AuthController {
    // bcrypt only reads the first 72 bytes, so longer passwords are refused rather than silently cut
    record Register(@NotNull Role role, @NotBlank @Size(max = 100) String name, @NotBlank @Email @Size(max = 200) String email,
                    @NotBlank @Size(min = 8, max = 72) String password, @Valid Geo.Point location,
                    @Min(1) @Max(10) Integer capacity) {}
    record Login(@NotBlank String email, @NotBlank String password) {}
    record Session(UUID id, Role role, String name, String token) {}
    private record Account(UUID id, String role, String name, String passwordHash) {}

    private final JdbcClient db;
    private final PasswordEncoder passwords;
    private final TokenService tokens;
    private final TomatoProperties props;
    private final String dummyHash;

    AuthController(JdbcClient db, PasswordEncoder passwords, TokenService tokens, TomatoProperties props) {
        this.db = db;
        this.passwords = passwords;
        this.tokens = tokens;
        this.props = props;
        this.dummyHash = passwords.encode("nobody");
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Session register(@Valid @RequestBody Register r) {
        if (r.role() == Role.ADMIN) throw ApiException.forbidden("Admins cannot sign up here");
        if (r.role() == Role.RESTAURANT && r.location() == null)
            throw ApiException.badRequest("VALIDATION_ERROR", "A restaurant needs a location");
        UUID id;
        try {
            id = db.sql("INSERT INTO users (role, name, email, password_hash) VALUES (?, ?, lower(?), ?) RETURNING id")
                    .params(r.role().name(), r.name(), r.email(), passwords.encode(r.password())).query(UUID.class).single();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("EMAIL_TAKEN", "This email already has an account");
        }
        Double lat = r.location() == null ? null : r.location().lat(), lng = r.location() == null ? null : r.location().lng();
        switch (r.role()) {
            case CUSTOMER -> db.sql("INSERT INTO customers (id, lat, lng) VALUES (:id, :lat, :lng)")
                    .param("id", id).param("lat", lat, java.sql.Types.DOUBLE).param("lng", lng, java.sql.Types.DOUBLE).update();
            case RESTAURANT -> db.sql("INSERT INTO restaurants (id, name, lat, lng) VALUES (?, ?, ?, ?)")
                    .params(id, r.name(), lat, lng).update();
            case RIDER -> db.sql("INSERT INTO riders (id, capacity) VALUES (?, ?)")
                    .params(id, r.capacity() == null ? 2 : r.capacity()).update();
            default -> throw new IllegalStateException();
        }
        return new Session(id, r.role(), r.name(), tokens.issue(id, r.role()));
    }

    @PostMapping("/login")
    public Session login(@Valid @RequestBody Login l) {
        Account user = db.sql("SELECT id, role, name, password_hash FROM users WHERE email = lower(?)").param(l.email())
                .query(Account.class).optional().orElse(null);
        // Always do the slow password check, so timing does not reveal which emails exist.
        boolean ok = passwords.matches(l.password(), user == null || user.passwordHash() == null ? dummyHash : user.passwordHash());
        if (user == null || user.passwordHash() == null || !ok)
            throw ApiException.unauthorized("BAD_CREDENTIALS", "Wrong email or password");
        Role role = Role.valueOf(user.role());
        return new Session(user.id(), role, user.name(), tokens.issue(user.id(), role));
    }

    /** The first admin comes from ADMIN_EMAIL / ADMIN_PASSWORD on the server, never from a public endpoint. */
    @EventListener(ApplicationReadyEvent.class)
    public void createAdmin() {
        if (props.adminEmail() == null || props.adminEmail().isBlank() || props.adminPassword() == null || props.adminPassword().isBlank()) return;
        db.sql("INSERT INTO users (role, name, email, password_hash) VALUES ('ADMIN', 'Admin', lower(?), ?) ON CONFLICT (email) DO NOTHING")
                .params(props.adminEmail(), passwords.encode(props.adminPassword())).update();
    }
}
