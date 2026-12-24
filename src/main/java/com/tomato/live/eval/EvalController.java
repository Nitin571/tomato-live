package com.tomato.live.eval;

import com.tomato.live.auth.Role;
import com.tomato.live.auth.TokenService;
import com.tomato.live.common.Geo;
import com.tomato.live.rider.LocationStore;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Test hook: hands out ready-made users with tokens. Exists only when EVAL_HOOKS_ENABLED=true; otherwise it is a 404. */
@RestController
@ConditionalOnProperty("tomato.eval-hooks-enabled")
class EvalController {
    record Request(@Min(0) @Max(1000) int riders, @Min(0) @Max(200) int restaurants, @Min(0) @Max(1000) int customers,
                   @NotNull @Valid Geo.Point near, @Min(1) @Max(10) Integer riderCapacity) {}
    record RiderActor(UUID id, String token, int capacity) {}
    record Actor(UUID id, String token) {}
    record Actors(List<RiderActor> riders, List<Actor> restaurants, List<Actor> customers) {}

    private final JdbcClient db;
    private final TokenService tokens;
    private final LocationStore locations;

    EvalController(JdbcClient db, TokenService tokens, LocationStore locations) {
        this.db = db;
        this.tokens = tokens;
        this.locations = locations;
    }

    @Operation(summary = "Test hook: create riders, restaurants and customers near a point")
    @SecurityRequirements
    @PostMapping("/api/eval/actors")
    @Transactional
    public Actors create(@Valid @RequestBody Request r) {
        int capacity = r.riderCapacity() == null ? 2 : r.riderCapacity();
        List<UUID> riders = users(Role.RIDER, r.riders());
        List<UUID> restaurants = users(Role.RESTAURANT, r.restaurants());
        List<UUID> customers = users(Role.CUSTOMER, r.customers());

        db.sql("INSERT INTO riders (id, capacity) SELECT unnest(?), ?").params(riders.toArray(UUID[]::new), capacity).update();
        for (UUID id : restaurants) {
            Geo.Point p = around(r.near(), 500);
            db.sql("INSERT INTO restaurants (id, name, lat, lng) VALUES (?, 'Test restaurant', ?, ?)").params(id, p.lat(), p.lng()).update();
        }
        for (UUID id : customers) {
            Geo.Point p = around(r.near(), 2500);
            db.sql("INSERT INTO customers (id, lat, lng) VALUES (?, ?, ?)").params(id, p.lat(), p.lng()).update();
        }
        // A starting position. A real ping replaces it, and riders with real pings are always preferred.
        for (UUID id : riders) locations.seed(id, around(r.near(), 1500));

        return new Actors(riders.stream().map(id -> new RiderActor(id, tokens.issue(id, Role.RIDER), capacity)).toList(),
                restaurants.stream().map(id -> new Actor(id, tokens.issue(id, Role.RESTAURANT))).toList(),
                customers.stream().map(id -> new Actor(id, tokens.issue(id, Role.CUSTOMER))).toList());
    }

    private List<UUID> users(Role role, int n) {
        return db.sql("INSERT INTO users (role, name) SELECT ?, 'Test ' || lower(?) || ' ' || i FROM generate_series(1, ?) i RETURNING id")
                .params(role.name(), role.name(), n).query(UUID.class).list();
    }

    /** A random point at most `metres` away. */
    private static Geo.Point around(Geo.Point c, double metres) {
        var rnd = ThreadLocalRandom.current();
        double angle = rnd.nextDouble() * 2 * Math.PI, d = metres * Math.sqrt(rnd.nextDouble()) / 111_320;
        return new Geo.Point(c.lat() + d * Math.sin(angle), c.lng() + d * Math.cos(angle) / Math.cos(Math.toRadians(c.lat())));
    }
}
