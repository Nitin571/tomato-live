package com.tomato.live.rider;

import com.tomato.live.auth.Caller;
import com.tomato.live.auth.Role;
import com.tomato.live.common.ApiException;
import com.tomato.live.common.Geo;
import com.tomato.live.dispatch.DispatchService;
import com.tomato.live.dispatch.OfferRepository;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/riders/{riderId}")
class RiderController {
    record PingResult(boolean ok, Instant receivedAt) {}
    record Offers(List<OfferRepository.OpenOffer> offers) {}
    record Load(int capacity, int activeLoad, int reservedLoad) {}
    record RiderView(UUID id, boolean online, Geo.Point location, int capacity, int activeLoad, int reservedLoad) {}

    private final LocationStore locations;
    private final OfferRepository offers;
    private final DispatchService dispatch;
    private final JdbcClient db;

    RiderController(LocationStore locations, OfferRepository offers, DispatchService dispatch, JdbcClient db) {
        this.locations = locations;
        this.offers = offers;
        this.dispatch = dispatch;
        this.db = db;
    }

    @Operation(summary = "Send my position (about every 5 seconds)", description = "Riders silent for 60 seconds go offline.")
    @PostMapping("/location")
    PingResult ping(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID riderId, @Valid @RequestBody Geo.Point body) {
        requireSelf(jwt, riderId);
        return new PingResult(true, locations.ping(riderId, body));
    }

    @Operation(summary = "My open offers")
    @GetMapping("/offers")
    Offers offers(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID riderId) {
        requireSelfOrAdmin(jwt, riderId);
        return new Offers(offers.openFor(riderId));
    }

    @Operation(summary = "Accept an offer", description = "409 OFFER_EXPIRED after the 30 second limit. Repeating a successful accept is safe.")
    @PostMapping("/offers/{offerId}/accept")
    DispatchService.Accepted accept(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID riderId, @PathVariable UUID offerId) {
        requireSelf(jwt, riderId);
        return dispatch.accept(riderId, offerId);
    }

    @Operation(summary = "Decline an offer", description = "The next rider is asked at once instead of after 30 seconds.")
    @PostMapping("/offers/{offerId}/reject")
    DispatchService.Rejected reject(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID riderId, @PathVariable UUID offerId) {
        requireSelf(jwt, riderId);
        return dispatch.reject(riderId, offerId);
    }

    @Operation(summary = "My state: online, position, load")
    @GetMapping
    RiderView me(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID riderId) {
        requireSelfOrAdmin(jwt, riderId);
        Load l = db.sql("SELECT capacity, active_load, reserved_load FROM riders WHERE id = ?").param(riderId)
                .query(Load.class).optional().orElseThrow(() -> ApiException.notFound("Rider"));
        return new RiderView(riderId, locations.isOnline(riderId), locations.find(riderId).orElse(null),
                l.capacity(), l.activeLoad(), l.reservedLoad());
    }

    private static void requireSelf(Jwt jwt, UUID riderId) {
        Caller c = Caller.of(jwt);
        if (!c.is(Role.RIDER) || !c.id().equals(riderId)) throw ApiException.forbidden("You can only act as yourself");
    }

    private static void requireSelfOrAdmin(Jwt jwt, UUID riderId) {
        if (!Caller.of(jwt).is(Role.ADMIN)) requireSelf(jwt, riderId);
    }
}
