package com.tomato.common;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Map;

public record ApiError(ErrorBody error) {

    public static ApiError of(String code, String message, String requestId) {
        return new ApiError(new ErrorBody(code, message, Map.of(), requestId));
    }

    public static ApiError of(String code, String message, Map<String, ?> details, String requestId) {
        return new ApiError(new ErrorBody(code, message, details == null ? Map.of() : details, requestId));
    }

    public record ErrorBody(
            String code,
            String message,
            Map<String, ?> details,
            @JsonProperty("request_id") String requestId
    ) {
    }
}
