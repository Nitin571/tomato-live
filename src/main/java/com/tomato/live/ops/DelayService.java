package com.tomato.live.ops;

import com.tomato.live.common.Geo;
import com.tomato.live.dispatch.OfferRepository;
import com.tomato.live.order.Order;
import com.tomato.live.rider.LocationStore;
import com.tomato.live.tracking.EtaService;
import java.time.Instant;
import org.springframework.stereotype.Service;

/** Collects the facts an order's delay report needs. Used by both support and ops, so they never disagree. */
@Service
public class DelayService {
    private final OfferRepository offers;
    private final LocationStore locations;
    private final EtaService etas;
    private final DelayClassifier classifier;

    DelayService(OfferRepository offers, LocationStore locations, EtaService etas, DelayClassifier classifier) {
        this.offers = offers;
        this.locations = locations;
        this.etas = etas;
        this.classifier = classifier;
    }

    public DelayClassifier.Report report(Order o) {
        Instant now = Instant.now();
        Geo.Point rider = o.riderId() == null || o.status().isFinal() ? null : locations.find(o.riderId()).orElse(null);
        EtaService.Eta eta = etas.estimate(o, rider, now);
        return classifier.classify(o, offers.history(o.id()), rider != null, eta.at() == null ? now : eta.at(), now);
    }
}
