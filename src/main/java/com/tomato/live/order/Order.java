package com.tomato.live.order;

import com.tomato.live.common.Geo;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** One row of the orders table, plus where its restaurant is. */
public record Order(
        UUID id, UUID customerId, UUID restaurantId, UUID riderId, OrderStatus status, String paymentStatus,
        String itemsJson, BigDecimal total, Geo.Point drop, Geo.Point restaurant, String restaurantName,
        String requestHash, String cancelReason, Instant createdAt, Instant promisedAt, Instant paidAt, Instant acceptedAt,
        Instant readyAt, Instant assignedAt, Instant pickedUpAt, Instant deliveredAt, Instant cancelledAt) {

    public boolean paid() {
        return "PAID".equals(paymentStatus);
    }
}
