package com.algotrade.authservice.dto;

import com.algotrade.authservice.util.EmailAddresses;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** The code from the sign-up email; the rest of the account was sent with /register/initiate. */
public record RegisterCompleteRequest(
		@NotBlank @Email
		String email,

		@NotBlank @Pattern(regexp = "\\d{6}", message = "Code must be 6 digits")
		String otp
		) {

	public RegisterCompleteRequest {
		email = EmailAddresses.normalize(email);
	}
}
