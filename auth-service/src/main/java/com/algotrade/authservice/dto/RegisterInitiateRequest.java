package com.algotrade.authservice.dto;

import com.algotrade.authservice.util.EmailAddresses;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * The sign-up form. {@code acceptTerms} covers the Terms, Privacy policy and Risk disclosure and is
 * required; {@code marketingOptIn} is optional. {@code role}: a code from GET /api/auth/register/roles,
 * absent means the default role. The password rules are checked by PasswordPolicy.
 */
public record RegisterInitiateRequest(
		@NotBlank(message = "Email is required")
		@Email(message = "Invalid email format")
		String email,

		@NotBlank @Size(max = 128, message = "Use at most 128 characters")
		String password,

		@Size(max = 50)
		String role,

		@NotNull @AssertTrue(message = "Accept the Terms, Privacy policy and Risk disclosure to continue")
		Boolean acceptTerms,

		Boolean marketingOptIn
		) {

	public RegisterInitiateRequest {
		email = EmailAddresses.normalize(email);
		marketingOptIn = Boolean.TRUE.equals(marketingOptIn); // optional: unchecked unless sent
	}
}
