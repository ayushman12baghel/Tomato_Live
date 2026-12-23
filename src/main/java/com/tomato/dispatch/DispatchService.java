package com.tomato.dispatch;

import com.tomato.config.AppProperties;
import com.tomato.dispatch.DispatchRepository.CreatedOffer;
import com.tomato.dispatch.DispatchRepository.DispatchOrderSnapshot;
import com.tomato.riders.RiderGeoStore;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class DispatchService {

    private static final Logger log = LoggerFactory.getLogger(DispatchService.class);
    private static final double[] SEARCH_RADII_KM = {3.0, 5.0, 10.0, 20.0};
    private static final int GEO_CANDIDATE_LIMIT = 50;

    private final DispatchRepository dispatchRepository;
    private final RiderGeoStore riderGeoStore;
    private final DispatchQueue dispatchQueue;
    private final AppProperties properties;

    public DispatchService(
            DispatchRepository dispatchRepository,
            RiderGeoStore riderGeoStore,
            DispatchQueue dispatchQueue,
            AppProperties properties
    ) {
        this.dispatchRepository = dispatchRepository;
        this.riderGeoStore = riderGeoStore;
        this.dispatchQueue = dispatchQueue;
        this.properties = properties;
    }

    public boolean dispatchOrder(UUID orderId) {
        Optional<DispatchOrderSnapshot> orderOpt = dispatchRepository.findOrderForDispatch(orderId);
        if (orderOpt.isEmpty()) {
            return false;
        }
        DispatchOrderSnapshot order = orderOpt.get();
        if (!"READY".equals(order.status()) || order.assignedRiderId() != null) {
            return false;
        }
        if (dispatchRepository.hasActivePendingOffer(orderId)) {
            return false;
        }

        int timeoutSeconds = properties.dispatch().offerTimeoutSeconds();
        long cooldownSeconds = properties.dispatch().offerCooldownSeconds();

        for (double radiusKm : SEARCH_RADII_KM) {
            List<UUID> onlineIds = riderGeoStore.findNearestOnlineRiders(
                    order.pickupLat(), order.pickupLng(), radiusKm, GEO_CANDIDATE_LIMIT);
            if (onlineIds.isEmpty()) {
                continue;
            }
            List<UUID> eligibleIds = dispatchRepository.selectEligibleRiders(orderId, onlineIds, cooldownSeconds);
            for (UUID riderId : eligibleIds) {
                Optional<CreatedOffer> created = dispatchRepository.tryCreateOffer(orderId, riderId, timeoutSeconds);
                if (created.isPresent()) {
                    CreatedOffer offer = created.get();
                    dispatchQueue.scheduleOfferTimeout(offer.offerId(), offer.expiresAt());
                    log.debug("Offered order {} to rider {} (offer {}, radius {} km)",
                            orderId, riderId, offer.offerId(), radiusKm);
                    return true;
                }
                // Stop if another worker already created a pending offer or assigned the order.
                if (dispatchRepository.hasActivePendingOffer(orderId)) {
                    return false;
                }
            }
        }

        // No eligible rider available right now — retry with delay instead of dropping or tight-looping.
        Instant retryAt = Instant.now().plusSeconds(properties.dispatch().retryDelaySeconds());
        dispatchQueue.scheduleRetry(orderId, retryAt);
        log.debug("No free rider for order {}; scheduled retry at {}", orderId, retryAt);
        return false;
    }

    public void expireOffer(UUID offerId) {
        Optional<UUID> expiredOrderId = dispatchRepository.expireOfferIfDue(offerId);
        expiredOrderId.ifPresent(orderId -> {
            log.debug("Expired offer {}; re-enqueueing order {}", offerId, orderId);
            dispatchQueue.enqueue(orderId);
        });
    }
}
