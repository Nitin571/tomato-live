package com.tomato.live.order;

import com.fasterxml.jackson.annotation.JsonRawValue;
import com.tomato.live.common.Geo;
import com.tomato.live.tracking.EtaService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** What the API shows for an order. */
public record OrderView(
        UUID id, OrderStatus status, BigDecimal total, String paymentStatus, UUID customerId, UUID restaurantId, String restaurantName, UUID riderId,
        @JsonRawValue String items, Geo.Point drop, Geo.Point restaurantLocation, Geo.Point riderLocation,
        Long etaSeconds, Instant etaAt, Instant promisedAt, Instant createdAt, Instant paidAt, Instant acceptedAt, Instant readyAt,
        Instant assignedAt, Instant pickedUpAt, Instant deliveredAt, Instant cancelledAt, String cancelReason) {

    static OrderView of(Order o, Geo.Point rider, EtaService.Eta eta) {
        return new OrderView(o.id(), o.status(), o.total(), o.paymentStatus(), o.customerId(), o.restaurantId(), o.restaurantName(), o.riderId(),
                o.itemsJson(), o.drop(), o.restaurant(), rider, eta.seconds(), eta.at(), o.promisedAt(), o.createdAt(), o.paidAt(),
                o.acceptedAt(), o.readyAt(), o.assignedAt(), o.pickedUpAt(), o.deliveredAt(), o.cancelledAt(), o.cancelReason());
    }
}
