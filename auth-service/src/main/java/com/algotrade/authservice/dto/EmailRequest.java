package com.algotrade.authservice.dto;

import com.algotrade.authservice.util.EmailAddresses;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;

public record EmailRequest(
		@NotBlank(message = "Email is required")
		@Email(message = "Invalid email format")
		String email) {

	public EmailRequest {
		email = EmailAddresses.normalize(email);
	}
}
