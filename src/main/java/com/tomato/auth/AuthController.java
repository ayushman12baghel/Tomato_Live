package com.tomato.auth;

import com.tomato.config.OpenApiConfig;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
@Tag(name = "Auth")
public class AuthController {

    @GetMapping("/me")
    @Operation(summary = "Return the authenticated caller's user ID and role")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME)
    public Map<String, Object> me(@AuthenticationPrincipal AuthPrincipal principal) {
        return Map.of(
                "id", principal.userId(),
                "role", principal.role().name().toLowerCase()
        );
    }
}
