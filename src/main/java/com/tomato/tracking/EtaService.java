package com.tomato.tracking;

import com.tomato.common.GeoUtils;
import com.tomato.orders.OrderDtos.LatLng;
import com.tomato.orders.OrderRecord;
import org.springframework.stereotype.Service;

@Service
public class EtaService {

    static final double CITY_SPEED_MPS = 25_000.0 / 3600.0; // 25 km/h
    static final int PREP_ESTIMATE_SECONDS = 600;           // 10 min
    static final int PICKUP_BUFFER_SECONDS = 180;           // 3 min

    public Integer computeEtaSeconds(OrderRecord order, LatLng riderLocation) {
        return switch (order.status()) {
            case DELIVERED -> 0;
            case CANCELLED -> null;
            case PLACED, ACCEPTED -> PREP_ESTIMATE_SECONDS
                    + travelSeconds(order.pickupLat(), order.pickupLng(), order.dropoffLat(), order.dropoffLng());
            case READY -> {
                int pickupToDropoff = travelSeconds(
                        order.pickupLat(), order.pickupLng(), order.dropoffLat(), order.dropoffLng());
                if (riderLocation != null) {
                    int riderToPickup = travelSeconds(
                            riderLocation.lat(), riderLocation.lng(), order.pickupLat(), order.pickupLng());
                    yield riderToPickup + PICKUP_BUFFER_SECONDS + pickupToDropoff;
                }
                yield PICKUP_BUFFER_SECONDS + pickupToDropoff;
            }
            case PICKED_UP -> {
                if (riderLocation != null) {
                    yield travelSeconds(
                            riderLocation.lat(), riderLocation.lng(), order.dropoffLat(), order.dropoffLng());
                }
                yield travelSeconds(order.pickupLat(), order.pickupLng(), order.dropoffLat(), order.dropoffLng());
            }
        };
    }

    private int travelSeconds(double lat1, double lng1, double lat2, double lng2) {
        double meters = GeoUtils.haversineMeters(lat1, lng1, lat2, lng2);
        return (int) Math.ceil(meters / CITY_SPEED_MPS);
    }
}
