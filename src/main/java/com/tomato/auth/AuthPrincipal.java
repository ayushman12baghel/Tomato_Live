package com.tomato.auth;

import java.util.UUID;

public record AuthPrincipal(UUID userId, Role role) {
}
