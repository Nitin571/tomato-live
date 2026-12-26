package com.tomato.live.demo;

import com.tomato.live.config.TomatoProperties;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The public test logins and three restaurants with menus, all in Jaipur. Only when DEMO_ACCOUNTS_ENABLED=true.
 * Running it again changes nothing.
 */
@Component
class DemoData {
    private record Dish(String name, String description, int price) {}

    private final JdbcClient db;
    private final PasswordEncoder passwords;
    private final TomatoProperties.Demo props;

    DemoData(JdbcClient db, PasswordEncoder passwords, TomatoProperties props) {
        this.db = db;
        this.passwords = passwords;
        this.props = props.demo();
    }

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void create() {
        if (!props.enabled()) return;
        boolean done = db.sql("SELECT EXISTS (SELECT 1 FROM users WHERE email = 'rider2@tomato.demo')").query(Boolean.class).single();
        if (done) return;
        String hash = passwords.encode(props.password());

        user("CUSTOMER", "Meera", "customer@tomato.demo", hash).ifPresent(id ->
                db.sql("INSERT INTO customers (id, lat, lng) VALUES (?, 26.9012, 75.8069)").param(id).update());
        user("RIDER", "Arjun", "rider@tomato.demo", hash).ifPresent(id ->
                db.sql("INSERT INTO riders (id, capacity) VALUES (?, 2)").param(id).update());
        user("RIDER", "Kabir", "rider2@tomato.demo", hash).ifPresent(id ->
                db.sql("INSERT INTO riders (id, capacity) VALUES (?, 2)").param(id).update());
        restaurant("Pyaaz & Co.", "Rajasthani", "restaurant@tomato.demo", hash, 26.9157, 75.8010, List.of(
                new Dish("Pyaaz kachori", "Flaky, onion-stuffed, with tamarind chutney", 60),
                new Dish("Dal baati churma", "Five dals, two baatis, plenty of ghee", 240),
                new Dish("Gatte ki sabzi", "Gram-flour dumplings in yoghurt gravy", 190),
                new Dish("Masala chaas", "Cold buttermilk with roasted cumin", 45)));
        restaurant("Slow Oven", "Wood-fired pizza", "pizza@tomato.demo", hash, 26.9068, 75.7893, List.of(
                new Dish("Margherita", "San Marzano tomato, mozzarella, basil", 320),
                new Dish("Burnt garlic & chilli", "For people who like it loud", 360),
                new Dish("Paneer tikka pizza", "Smoked paneer, pickled onion", 390),
                new Dish("Tomato soup", "Roasted for three hours", 150)));
        restaurant("Dosa Darshini", "South Indian", "dosa@tomato.demo", hash, 26.8946, 75.7951, List.of(
                new Dish("Masala dosa", "Crisp outside, soft potato inside", 120),
                new Dish("Podi idli", "Tossed in gunpowder and ghee", 95),
                new Dish("Curd rice", "Tempered with mustard and curry leaf", 110),
                new Dish("Filter coffee", "Strong, frothy, steel tumbler", 50)));
        user("ADMIN", "Ops desk", "ops@tomato.demo", hash);
    }

    private void restaurant(String name, String cuisine, String email, String hash, double lat, double lng, List<Dish> menu) {
        user("RESTAURANT", name, email, hash).ifPresent(id -> {
            db.sql("INSERT INTO restaurants (id, name, cuisine, lat, lng) VALUES (?, ?, ?, ?, ?)").params(id, name, cuisine, lat, lng).update();
            for (int i = 0; i < menu.size(); i++) {
                Dish d = menu.get(i);
                db.sql("INSERT INTO menu_items (restaurant_id, name, description, price, position) VALUES (?, ?, ?, ?, ?)")
                        .params(id, d.name(), d.description(), d.price(), i).update();
            }
        });
    }

    /** Empty when the account is already there, for example because two servers started together. */
    private Optional<UUID> user(String role, String name, String email, String hash) {
        return db.sql("INSERT INTO users (role, name, email, password_hash) VALUES (?, ?, ?, ?) ON CONFLICT (email) DO NOTHING RETURNING id")
                .params(role, name, email, hash).query(UUID.class).optional();
    }
}
