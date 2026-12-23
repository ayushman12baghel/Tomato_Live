package com.tomato.riders;

import com.tomato.auth.AuthPrincipal;
import com.tomato.config.OpenApiConfig;
import com.tomato.dispatch.OfferService;
import com.tomato.riders.RiderDtos.AcceptOfferResponse;
import com.tomato.riders.RiderDtos.LocationPingRequest;
import com.tomato.riders.RiderDtos.LocationPingResponse;
import com.tomato.riders.RiderDtos.RiderOffersResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/riders")
@Tag(name = "Riders & Offers")
@SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME)
public class RiderController {

    private final RiderLocationService locationService;
    private final OfferService offerService;

    public RiderController(RiderLocationService locationService, OfferService offerService) {
        this.locationService = locationService;
        this.offerService = offerService;
    }

    @PostMapping("/{id}/location")
    @Operation(summary = "Ingest high-frequency rider GPS ping (Redis GEO + 60s heartbeat)")
    public LocationPingResponse updateLocation(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID id,
            @Valid @RequestBody LocationPingRequest request
    ) {
        return locationService.ingestLocation(principal, id, request.lat(), request.lng());
    }

    @GetMapping("/{id}/offers")
    @Operation(summary = "List active pending, unexpired offers for this rider")
    public RiderOffersResponse getOffers(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID id
    ) {
        return offerService.getOffersForRider(principal, id);
    }

    @PostMapping("/{id}/offers/{offerId}/accept")
    @Operation(summary = "Atomically accept an offer (prevents double assignment and over-capacity)")
    public AcceptOfferResponse acceptOffer(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID id,
            @PathVariable UUID offerId
    ) {
        return offerService.acceptOffer(principal, id, offerId);
    }
}
