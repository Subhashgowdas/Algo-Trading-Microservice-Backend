package com.algotrade.authservice.dto;

import java.time.Instant;

public record UserProfileResponse(
        String email,
        String role,
        Instant createdAt
) {}
