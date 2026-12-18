package com.algotrade.authservice.dto;

import com.algotrade.authservice.util.EmailAddresses;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record RegisterCompleteRequest(
		@NotBlank @Email
		String email,

		@NotBlank @Pattern(regexp = "\\d{6}", message = "Code must be 6 digits")
		String otp,

		@NotBlank @Size(min = 8, message = "Password must be at least 8 characters")
		String password,

		/** Optional: a code from GET /api/auth/register/roles; absent means the default role. */
		@Size(max = 50)
		String role
		) {

	public RegisterCompleteRequest {
		email = EmailAddresses.normalize(email);
	}
}
