package com.tomato.riders;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomato.auth.AuthPrincipal;
import com.tomato.auth.Role;
import com.tomato.common.ApiException;
import com.tomato.common.TrackingEventPublisher;
import com.tomato.riders.RiderDtos.LocationPingResponse;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

@ExtendWith(MockitoExtension.class)
class RiderLocationServiceTest {

    @Mock
    private RiderGeoStore geoStore;

    @Mock
    private TrackingEventPublisher trackingPublisher;

    @InjectMocks
    private RiderLocationService service;

    @Test
    void rejectsDifferentRiderAndNonRiderRoles() {
        UUID riderId = UUID.randomUUID();
        AuthPrincipal otherRider = new AuthPrincipal(UUID.randomUUID(), Role.RIDER);
        AuthPrincipal customer = new AuthPrincipal(UUID.randomUUID(), Role.CUSTOMER);

        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ApiException.class,
                () -> service.ingestLocation(otherRider, riderId, 12.97, 77.59)).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ApiException.class,
                () -> service.ingestLocation(customer, riderId, 12.97, 77.59)).getStatus());
    }

    @Test
    void updatesRedisAndPublishesToActiveOrders() {
        UUID riderId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        AuthPrincipal rider = new AuthPrincipal(riderId, Role.RIDER);

        when(geoStore.recordLocationAndGetActiveOrders(riderId, 12.9716, 77.5946))
                .thenReturn(Set.of(orderId.toString()));

        LocationPingResponse resp = service.ingestLocation(rider, riderId, 12.9716, 77.5946);
        assertEquals(true, resp.ok());
        assertEquals(riderId, resp.riderId());
        assertEquals(1, resp.activeOrdersNotified());
        verify(trackingPublisher).publishRiderLocation(orderId, riderId, 12.9716, 77.5946);
    }
}
