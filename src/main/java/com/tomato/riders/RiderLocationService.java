package com.tomato.riders;

import com.tomato.auth.AuthPrincipal;
import com.tomato.auth.Role;
import com.tomato.common.ApiException;
import com.tomato.common.TrackingEventPublisher;
import com.tomato.riders.RiderDtos.LocationPingResponse;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class RiderLocationService {

    private final RiderGeoStore geoStore;
    private final TrackingEventPublisher trackingPublisher;

    public RiderLocationService(RiderGeoStore geoStore, TrackingEventPublisher trackingPublisher) {
        this.geoStore = geoStore;
        this.trackingPublisher = trackingPublisher;
    }

    public LocationPingResponse ingestLocation(AuthPrincipal actor, UUID riderId, double lat, double lng) {
        requireRiderOwnerOrAdmin(actor, riderId);
        Set<String> activeOrders = geoStore.recordLocationAndGetActiveOrders(riderId, lat, lng);
        int notified = 0;
        for (String orderIdStr : activeOrders) {
            try {
                trackingPublisher.publishRiderLocation(UUID.fromString(orderIdStr), riderId, lat, lng);
                notified++;
            } catch (IllegalArgumentException ignored) {
                // Ignore malformed cached order IDs.
            }
        }
        return new LocationPingResponse(true, riderId, notified);
    }

    public static void requireRiderOwnerOrAdmin(AuthPrincipal actor, UUID riderId) {
        if (actor.role() == Role.ADMIN) {
            return;
        }
        if (actor.role() != Role.RIDER || !actor.userId().equals(riderId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN",
                    "Only the matching rider or admin may access this rider resource");
        }
    }
}
