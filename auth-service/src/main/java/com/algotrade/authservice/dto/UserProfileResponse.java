package com.algotrade.authservice.dto;

import java.time.Instant;
import java.util.List;

/** The caller's own account; {@code roles} as they stand now (the token may be up to 15 minutes older). */
public record UserProfileResponse(
        String email,
        List<String> roles,
        Instant createdAt
) {}
