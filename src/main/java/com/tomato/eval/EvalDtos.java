package com.tomato.eval;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import java.util.UUID;

public final class EvalDtos {

    private EvalDtos() {
    }

    public record Near(
            @DecimalMin("-90.0") @DecimalMax("90.0") double lat,
            @DecimalMin("-180.0") @DecimalMax("180.0") double lng
    ) {
    }

    public record EvalActorsRequest(
            @Min(0) @Max(500) Integer riders,
            @Min(0) @Max(500) Integer restaurants,
            @Min(0) @Max(500) Integer customers,
            @Valid Near near,
            @JsonProperty("rider_capacity") @Min(1) @Max(20) Integer riderCapacity
    ) {
    }

    public record EvalRider(UUID id, String token, int capacity) {
    }

    public record EvalRestaurant(UUID id, String token) {
    }

    public record EvalCustomer(UUID id, String token) {
    }

    public record EvalActorsResponse(
            List<EvalRider> riders,
            List<EvalRestaurant> restaurants,
            List<EvalCustomer> customers
    ) {
    }
}
