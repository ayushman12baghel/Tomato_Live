package com.tomato.dispatch;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomato.config.AppProperties;
import com.tomato.dispatch.DispatchRepository.CreatedOffer;
import com.tomato.dispatch.DispatchRepository.DispatchOrderSnapshot;
import com.tomato.riders.RiderGeoStore;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class DispatchServiceTest {

    @Mock
    private DispatchRepository dispatchRepository;

    @Mock
    private RiderGeoStore riderGeoStore;

    @Mock
    private DispatchQueue dispatchQueue;

    private DispatchService service;

    @BeforeEach
    void setUp() {
        AppProperties props = new AppProperties(
                new AppProperties.Jwt("test-secret-key-must-be-at-least-32-bytes-long!", 24),
                new AppProperties.Eval(true),
                new AppProperties.Payments("whsec_test", 300),
                new AppProperties.Geo(12.9716, 77.5946),
                new AppProperties.Rider(60),
                new AppProperties.Dispatch(false, 30, 3, 120, 30000),
                new AppProperties.Tracking(false, 15),
                new AppProperties.Llm("http://localhost:11434/v1", "ollama", "qwen2.5:3b", 20, 3)
        );
        service = new DispatchService(dispatchRepository, riderGeoStore, dispatchQueue, props);
    }

    @Test
    void expandsRadiusAndCreatesOffer() {
        UUID orderId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        UUID offerId = UUID.randomUUID();
        Instant expiresAt = Instant.now().plusSeconds(30);

        when(dispatchRepository.findOrderForDispatch(orderId))
                .thenReturn(Optional.of(new DispatchOrderSnapshot(orderId, "READY", null, 12.97, 77.59)));
        when(dispatchRepository.hasActivePendingOffer(orderId)).thenReturn(false);
        when(riderGeoStore.findNearestOnlineRiders(12.97, 77.59, 3.0, 50)).thenReturn(List.of());
        when(riderGeoStore.findNearestOnlineRiders(12.97, 77.59, 5.0, 50)).thenReturn(List.of(riderId));
        when(dispatchRepository.selectEligibleRiders(orderId, List.of(riderId), 120)).thenReturn(List.of(riderId));
        when(dispatchRepository.tryCreateOffer(orderId, riderId, 30))
                .thenReturn(Optional.of(new CreatedOffer(offerId, expiresAt)));

        assertTrue(service.dispatchOrder(orderId));
        verify(dispatchQueue).scheduleOfferTimeout(offerId, expiresAt);
        verify(dispatchQueue, never()).scheduleRetry(any(), any());
    }

    @Test
    void schedulesDelayedRetryWhenNoRiderIsAvailable() {
        UUID orderId = UUID.randomUUID();
        when(dispatchRepository.findOrderForDispatch(orderId))
                .thenReturn(Optional.of(new DispatchOrderSnapshot(orderId, "READY", null, 12.97, 77.59)));
        when(dispatchRepository.hasActivePendingOffer(orderId)).thenReturn(false);
        when(riderGeoStore.findNearestOnlineRiders(eq(12.97), eq(77.59), any(Double.class), eq(50)))
                .thenReturn(List.of());

        assertFalse(service.dispatchOrder(orderId));
        verify(dispatchQueue).scheduleRetry(eq(orderId), any(Instant.class));
    }

    @Test
    void skipsOrderThatIsAlreadyAssignedOrNotReady() {
        UUID orderId = UUID.randomUUID();
        when(dispatchRepository.findOrderForDispatch(orderId))
                .thenReturn(Optional.of(new DispatchOrderSnapshot(orderId, "READY", UUID.randomUUID(), 12.97, 77.59)));

        assertFalse(service.dispatchOrder(orderId));
        verify(riderGeoStore, never()).findNearestOnlineRiders(any(Double.class), any(Double.class), any(Double.class), any(Integer.class));
    }

    @Test
    void expireOfferReEnqueuesOnlyWhenRowActuallyExpired() {
        UUID offerId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();

        when(dispatchRepository.expireOfferIfDue(offerId))
                .thenReturn(Optional.of(orderId))
                .thenReturn(Optional.empty());

        service.expireOffer(offerId);
        verify(dispatchQueue).enqueue(orderId);

        service.expireOffer(offerId);
        verify(dispatchQueue).enqueue(orderId);
    }
}
