package com.tomato.live.order;

import com.tomato.live.auth.Role;
import java.util.Set;

/** The order state machine. This table is the only place that says which moves are legal. */
public enum OrderStatus {
    PLACED, ACCEPTED, READY, PICKED_UP, DELIVERED, CANCELLED;

    public Set<OrderStatus> next() {
        return switch (this) {
            case PLACED -> Set.of(ACCEPTED, CANCELLED);
            case ACCEPTED -> Set.of(READY, CANCELLED);
            case READY -> Set.of(PICKED_UP, CANCELLED);
            case PICKED_UP -> Set.of(DELIVERED);      // too late to cancel: the food is on the bike
            case DELIVERED, CANCELLED -> Set.of();
        };
    }

    public boolean isFinal() {
        return next().isEmpty();
    }

    /** Who may ask for a legal move. */
    public static boolean roleMay(Role role, OrderStatus from, OrderStatus to) {
        if (role == Role.ADMIN) return true;
        return switch (to) {
            case ACCEPTED, READY -> role == Role.RESTAURANT;
            case PICKED_UP, DELIVERED -> role == Role.RIDER;
            // customers can cancel until the food is cooked; after that only the restaurant (or an admin) can
            case CANCELLED -> role == Role.RESTAURANT || (role == Role.CUSTOMER && from != READY);
            case PLACED -> false;
        };
    }
}
