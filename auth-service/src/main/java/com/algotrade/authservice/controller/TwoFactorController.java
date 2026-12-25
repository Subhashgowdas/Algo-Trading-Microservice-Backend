package com.algotrade.authservice.controller;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.algotrade.authservice.dto.TwoFactorDtos.BackupCodesView;
import com.algotrade.authservice.dto.TwoFactorDtos.CodeRequest;
import com.algotrade.authservice.dto.TwoFactorDtos.SetupView;
import com.algotrade.authservice.dto.TwoFactorDtos.StatusView;
import com.algotrade.authservice.entity.User;
import com.algotrade.authservice.repository.UserRepository;
import com.algotrade.authservice.service.twofactor.TrustedDeviceService;
import com.algotrade.authservice.service.twofactor.TwoFactorService;
import com.algotrade.authservice.service.twofactor.TwoFactorService.Enrollment;
import com.algotrade.authservice.service.twofactor.TwoFactorService.Status;
import com.algotrade.security.AuthenticatedUser;

import jakarta.validation.Valid;

/**
 * The caller's two-factor settings (Settings, Security). Needs an access token. Changing anything
 * needs a current code from the authenticator app.
 */
@RestController
@RequestMapping("/api/auth/2fa")
public class TwoFactorController {

	private final TwoFactorService twoFactor;
	private final TrustedDeviceService trustedDevices;
	private final UserRepository users;

	public TwoFactorController(TwoFactorService twoFactor, TrustedDeviceService trustedDevices, UserRepository users) {
		this.twoFactor = twoFactor;
		this.trustedDevices = trustedDevices;
		this.users = users;
	}

	@GetMapping
	public StatusView status(@AuthenticationPrincipal AuthenticatedUser caller) {
		Status status = twoFactor.status(caller.userId());
		return new StatusView(status.enabled(), status.required(), status.enabledAt(), status.backupCodesLeft(),
				status.trustedBrowsers());
	}

	/** Where two-factor is not set up yet: the QR code to scan. */
	@PostMapping("/enroll")
	public SetupView enroll(@AuthenticationPrincipal AuthenticatedUser caller) {
		Enrollment enrollment = twoFactor.startEnrollment(caller.userId(), user(caller).getEmail());
		return new SetupView(enrollment.secret(), enrollment.otpauthUri(), enrollment.account());
	}

	@PostMapping("/enroll/confirm")
	public BackupCodesView confirmEnrollment(@AuthenticationPrincipal AuthenticatedUser caller,
			@Valid @RequestBody CodeRequest request) {
		return new BackupCodesView(twoFactor.finishEnrollment(caller.userId(), request.code()));
	}

	/** New backup codes; the old ones stop working. */
	@PostMapping("/backup-codes")
	public BackupCodesView regenerateBackupCodes(@AuthenticationPrincipal AuthenticatedUser caller,
			@Valid @RequestBody CodeRequest request) {
		return new BackupCodesView(twoFactor.regenerateBackupCodes(caller.userId(), request.code()));
	}

	/** 409 TWO_FACTOR_REQUIRED where the platform requires two-factor for every account. */
	@PostMapping("/disable")
	public ResponseEntity<Void> disable(@AuthenticationPrincipal AuthenticatedUser caller,
			@Valid @RequestBody CodeRequest request) {
		twoFactor.disable(caller.userId(), request.code());
		return ResponseEntity.noContent().build();
	}

	/** Every trusted browser asks for a code again at its next sign-in. */
	@DeleteMapping("/trusted-browsers")
	public ResponseEntity<Void> forgetTrustedBrowsers(@AuthenticationPrincipal AuthenticatedUser caller) {
		trustedDevices.forgetAll(caller.userId());
		return ResponseEntity.noContent().build();
	}

	private User user(AuthenticatedUser caller) {
		return users.findById(caller.userId())
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Account is no longer active"));
	}
}
