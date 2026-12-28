package com.algotrade.authservice.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** {@code resetToken}: from POST /api/auth/reset-password/verify-code. */
public record ResetPasswordRequest(
        @NotBlank @Size(max = 100) String resetToken,
        @NotBlank @Size(max = 128, message = "Use at most 128 characters") String newPassword
) {}
