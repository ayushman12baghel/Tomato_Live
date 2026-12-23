package com.tomato.support;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class SupportDtos {

    private SupportDtos() {
    }

    public record SupportAskRequest(
            @JsonProperty("order_id") UUID orderId,
            @NotBlank @Size(max = 1000) String question
    ) {
    }

    public record ToolCallAudit(
            String tool,
            Map<String, Object> arguments,
            boolean ok
    ) {
    }

    public record SupportAskResponse(
            String answer,
            @JsonProperty("order_id") UUID orderId,
            String status,
            @JsonProperty("delay_reason") String delayReason,
            @JsonProperty("tool_calls") List<ToolCallAudit> toolCalls,
            boolean fallback
    ) {
    }
}
