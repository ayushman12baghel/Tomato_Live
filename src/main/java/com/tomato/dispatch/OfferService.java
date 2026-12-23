package com.tomato.dispatch;

import com.tomato.auth.AuthPrincipal;
import com.tomato.common.TrackingEventPublisher;
import com.tomato.orders.OrderDtos.LatLng;
import com.tomato.riders.RiderDtos.AcceptOfferResponse;
import com.tomato.riders.RiderDtos.RiderOffersResponse;
import com.tomato.riders.RiderGeoStore;
import com.tomato.riders.RiderLocationService;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class OfferService {

    private static final Logger log = LoggerFactory.getLogger(OfferService.class);

    private final DispatchRepository dispatchRepository;
    private final RiderGeoStore riderGeoStore;
    private final TrackingEventPublisher trackingPublisher;

    public OfferService(
            DispatchRepository dispatchRepository,
            RiderGeoStore riderGeoStore,
            TrackingEventPublisher trackingPublisher
    ) {
        this.dispatchRepository = dispatchRepository;
        this.riderGeoStore = riderGeoStore;
        this.trackingPublisher = trackingPublisher;
    }

    public RiderOffersResponse getOffersForRider(AuthPrincipal actor, UUID riderId) {
        RiderLocationService.requireRiderOwnerOrAdmin(actor, riderId);
        return new RiderOffersResponse(dispatchRepository.findActiveOffersForRider(riderId));
    }

    public AcceptOfferResponse acceptOffer(AuthPrincipal actor, UUID riderId, UUID offerId) {
        RiderLocationService.requireRiderOwnerOrAdmin(actor, riderId);
        UUID orderId = dispatchRepository.acceptOfferAtomic(offerId, riderId);

        // Runs AFTER acceptOfferAtomic's transaction commits so Redis stays consistent with Postgres.
        // Fail-soft here so a transient Redis hiccup never reports 500 for a committed assignment.
        Double lat = null;
        Double lng = null;
        try {
            riderGeoStore.addActiveOrder(riderId, orderId);
            Optional<LatLng> loc = riderGeoStore.getRiderLocation(riderId);
            lat = loc.map(LatLng::lat).orElse(null);
            lng = loc.map(LatLng::lng).orElse(null);
        } catch (RuntimeException ex) {
            log.warn("Post-commit Redis update failed for rider {} order {}: {}", riderId, orderId, ex.getMessage());
        }
        trackingPublisher.publishRiderAssigned(orderId, riderId, lat, lng);

        return new AcceptOfferResponse(offerId, orderId, riderId, "ACCEPTED", "READY");
    }
}
