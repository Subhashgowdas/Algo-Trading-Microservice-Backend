package com.algotrade.authservice.dto;

import java.time.Instant;

/** Proves the reset code was right; send it with the new password before {@code expiresAt}. */
public record ResetTokenResponse(String resetToken, Instant expiresAt) {}
