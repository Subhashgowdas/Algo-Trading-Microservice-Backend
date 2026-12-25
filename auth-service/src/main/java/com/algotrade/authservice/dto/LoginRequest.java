package com.algotrade.authservice.dto;

import com.algotrade.authservice.util.EmailAddresses;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** {@code trustToken}: the browser's "trusted for 30 days" token, if it has one (skips the code). */
public record LoginRequest(
		@NotBlank @Email String email,
		@NotBlank @Size(max = 1024) String password,
		@Size(max = 100) String trustToken
		) {

	public LoginRequest {
		email = EmailAddresses.normalize(email);
	}
}
