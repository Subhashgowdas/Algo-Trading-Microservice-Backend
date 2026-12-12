package com.algotrade.authservice.security;

import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * Checks a password in the same time whether or not the account exists.
 *
 * <p>Without this, an unknown email returns immediately while a known one pays for a bcrypt
 * check, so response time reveals which emails have accounts.
 */
@Component
public class PasswordVerifier {

	private final PasswordEncoder passwordEncoder;
	private final String dummyHash;

	public PasswordVerifier(PasswordEncoder passwordEncoder) {
		this.passwordEncoder = passwordEncoder;
		this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
	}

	/** @param storedHash the account's hash, or {@code null} if there is no such account */
	public boolean matches(String rawPassword, @Nullable String storedHash) {
		if (storedHash == null) {
			passwordEncoder.matches(rawPassword, dummyHash);
			return false;
		}
		return passwordEncoder.matches(rawPassword, storedHash);
	}
}
