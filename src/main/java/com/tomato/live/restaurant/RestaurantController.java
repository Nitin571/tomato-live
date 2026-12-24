package com.tomato.live.restaurant;

import com.tomato.live.common.Geo;
import com.tomato.live.config.TomatoProperties;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** What the shop window needs before anyone logs in. */
@RestController
class RestaurantController {
    record MenuItem(String name, String description, BigDecimal price) {}
    record Restaurant(UUID id, String name, String cuisine, Geo.Point location, List<MenuItem> menu) {}
    record Restaurants(List<Restaurant> restaurants) {}
    record AppConfig(boolean demoAccounts, boolean testHooks) {}

    private final JdbcClient db;
    private final TomatoProperties props;

    RestaurantController(JdbcClient db, TomatoProperties props) {
        this.db = db;
        this.props = props;
    }

    @Operation(summary = "Restaurants that have a menu")
    @SecurityRequirements
    @GetMapping("/api/restaurants")
    Restaurants list() {
        Map<UUID, Restaurant> all = new LinkedHashMap<>();
        db.sql("""
                SELECT r.id, r.name, r.cuisine, r.lat, r.lng, m.name AS item, m.description, m.price
                FROM restaurants r JOIN menu_items m ON m.restaurant_id = r.id ORDER BY r.name, r.id, m.position""").query(rs -> {
            UUID id = rs.getObject("id", UUID.class);
            if (!all.containsKey(id)) all.put(id, new Restaurant(id, rs.getString("name"), rs.getString("cuisine"),
                    new Geo.Point(rs.getDouble("lat"), rs.getDouble("lng")), new ArrayList<>()));
            all.get(id).menu().add(new MenuItem(rs.getString("item"), rs.getString("description"), rs.getBigDecimal("price")));
        });
        return new Restaurants(List.copyOf(all.values()));
    }

    @Operation(summary = "Which demo features this server has switched on")
    @SecurityRequirements
    @GetMapping("/api/config")
    AppConfig config() {
        return new AppConfig(props.demo().enabled(), props.evalHooksEnabled());
    }
}
