package com.tomato.support;

import com.tomato.auth.AuthPrincipal;
import com.tomato.config.OpenApiConfig;
import com.tomato.support.SupportDtos.SupportAskRequest;
import com.tomato.support.SupportDtos.SupportAskResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/support")
@Tag(name = "AI Support")
@SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME)
public class SupportController {

    private final SupportAgentService supportAgentService;

    public SupportController(SupportAgentService supportAgentService) {
        this.supportAgentService = supportAgentService;
    }

    @PostMapping("/ask")
    @Operation(summary = "Ask grounded order support questions using real tool calls and ops delay classification")
    public SupportAskResponse ask(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @RequestBody SupportAskRequest request
    ) {
        return supportAgentService.ask(principal, request);
    }
}
