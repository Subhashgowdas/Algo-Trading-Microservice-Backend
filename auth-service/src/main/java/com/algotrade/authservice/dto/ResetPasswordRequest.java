package com.algotrade.authservice.dto;

import com.algotrade.authservice.util.EmailAddresses;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record ResetPasswordRequest(
        @NotBlank @Email String email,
        @NotBlank @Pattern(regexp = "\\d{6}", message = "Code must be 6 digits") String token,
        @NotBlank @Size(min = 8, message = "Password must be at least 8 characters")
        String newPassword
) {

	public ResetPasswordRequest {
		email = EmailAddresses.normalize(email);
	}
}
