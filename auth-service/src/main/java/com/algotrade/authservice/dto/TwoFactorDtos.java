package com.algotrade.authservice.dto;

import java.time.Instant;
import java.util.List;

import com.algotrade.authservice.service.twofactor.TwoFactorService.Method;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Bodies of the two-factor endpoints: sign-in steps (/api/auth/login/2fa/**) and Settings (/api/auth/2fa). */
public final class TwoFactorDtos {

	private TwoFactorDtos() {}

	/** {@code challengeToken}: from the login response. */
	public record ChallengeRequest(@NotBlank @Size(max = 100) String challengeToken) {}

	/**
	 * {@code method}: TOTP (default, 6 digits from the app) or BACKUP_CODE (ABCDE-FGHJK).
	 * {@code trustDevice}: skip the code on this browser for 30 days.
	 */
	public record VerifyRequest(
			@NotBlank @Size(max = 100) String challengeToken,
			@NotBlank @Size(max = 20) String code,
			Method method,
			Boolean trustDevice) {

		public VerifyRequest {
			method = method == null ? Method.TOTP : method;
			trustDevice = Boolean.TRUE.equals(trustDevice);
		}
	}

	public record ConfirmSetupRequest(
			@NotBlank @Size(max = 100) String challengeToken,
			@NotBlank @Size(max = 20) String code,
			Boolean trustDevice) {

		public ConfirmSetupRequest {
			trustDevice = Boolean.TRUE.equals(trustDevice);
		}
	}

	/** A current code from the authenticator app (Settings actions). */
	public record CodeRequest(@NotBlank @Size(max = 20) String code) {}

	/** {@code secret}: Base32, for typing in by hand; {@code otpauthUri}: what the QR code holds. */
	public record SetupView(String secret, String otpauthUri, String account) {}

	public record StatusView(boolean enabled, boolean required, Instant enabledAt, long backupCodesLeft,
			long trustedBrowsers) {}

	/** Shown once: only their hashes are kept. */
	public record BackupCodesView(List<String> backupCodes) {}
}
