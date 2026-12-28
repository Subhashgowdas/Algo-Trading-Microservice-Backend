package com.algotrade.authservice.service.twofactor;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.authservice.auth.config.TwoFactorProperties;
import com.algotrade.authservice.entity.BackupCode;
import com.algotrade.authservice.entity.UserTwoFactor;
import com.algotrade.authservice.exception.InvalidOtpException;
import com.algotrade.authservice.exception.TooManyRequestsException;
import com.algotrade.authservice.exception.TwoFactorStateException;
import com.algotrade.authservice.repository.BackupCodeRepository;
import com.algotrade.authservice.repository.UserTwoFactorRepository;
import com.algotrade.authservice.service.ratelimit.RateLimiter;
import com.algotrade.authservice.service.ratelimit.RateLimiter.Decision;
import com.algotrade.common.cache.CacheService;

/**
 * Two-factor sign-in with an authenticator app (TOTP) and single-use backup codes.
 *
 * <ul>
 *   <li>Secrets are encrypted at rest ({@link SecretCipher}); a pending secret (shown while the user
 *       scans the QR code) is encrypted too, with its own context. A user has one pending secret, whether
 *       they set up while signing in or in Settings: whoever leaves and comes back sees the same QR code.</li>
 *   <li>A code is accepted once: the step of the last accepted code is stored, under a row lock.</li>
 *   <li>Wrong codes at sign-in are limited per user ({@code app.two-factor.verify-attempts} per
 *       {@code verify-window}), across sign-ins and Settings; this fails closed. During setup
 *       they are not: the user has the secret on screen, so there is nothing to guess.</li>
 * </ul>
 */
@Service
public class TwoFactorService {

	private static final String ATTEMPTS_KEY = "mfa-verify:";
	private static final String ENROLL_PREFIX = "auth:mfa:enroll:";
	private static final String WRONG_CODE = "That code didn't work. Check your authenticator app and try again.";

	public enum Method { TOTP, BACKUP_CODE }

	public record Status(boolean enabled, boolean required, Instant enabledAt, long backupCodesLeft,
			long trustedBrowsers) {}

	/** What the setup screen shows: the secret for manual entry and the link in the QR code. */
	public record Enrollment(String secret, String otpauthUri, String account) {}

	private final UserTwoFactorRepository twoFactors;
	private final BackupCodeRepository backupCodes;
	private final TrustedDeviceService trustedDevices;
	private final SecretCipher cipher;
	private final RateLimiter rateLimiter;
	private final CacheService cache;
	private final TwoFactorProperties properties;
	private final Clock clock;
	private final SecureRandom random = new SecureRandom();

	@Autowired
	public TwoFactorService(UserTwoFactorRepository twoFactors, BackupCodeRepository backupCodes,
			TrustedDeviceService trustedDevices, SecretCipher cipher, RateLimiter rateLimiter, CacheService cache,
			TwoFactorProperties properties) {
		this(twoFactors, backupCodes, trustedDevices, cipher, rateLimiter, cache, properties, Clock.systemUTC());
	}

	TwoFactorService(UserTwoFactorRepository twoFactors, BackupCodeRepository backupCodes,
			TrustedDeviceService trustedDevices, SecretCipher cipher, RateLimiter rateLimiter, CacheService cache,
			TwoFactorProperties properties, Clock clock) {
		this.twoFactors = twoFactors;
		this.backupCodes = backupCodes;
		this.trustedDevices = trustedDevices;
		this.cipher = cipher;
		this.rateLimiter = rateLimiter;
		this.cache = cache;
		this.properties = properties;
		this.clock = clock;
	}

	public boolean isRequired() {
		return properties.required();
	}

	@Transactional(readOnly = true)
	public boolean isEnabled(long userId) {
		return twoFactors.existsById(userId);
	}

	@Transactional(readOnly = true)
	public Status status(long userId) {
		Optional<UserTwoFactor> twoFactor = twoFactors.findById(userId);
		return new Status(twoFactor.isPresent(), properties.required(),
				twoFactor.map(UserTwoFactor::getEnabledAt).orElse(null),
				twoFactor.isPresent() ? backupCodes.countByUserIdAndUsedAtIsNull(userId) : 0,
				trustedDevices.count(userId));
	}

	// ------------------------------------------------------------------ setup

	/** Makes sure the user has a secret to scan: the one of a setup they left, else a new one. */
	public void prepareSetup(long userId) {
		String pending = pendingSecret(userId)
				.orElseGet(() -> cipher.encrypt(Totp.newSecret(random), pendingContext(userId)));
		cache.set(ENROLL_PREFIX + userId, pending, properties.setupSecretTtl().toSeconds(), TimeUnit.SECONDS);
	}

	/** Forgets a setup that was left: whoever saw its QR code must not know the secret of a later one. */
	public void forgetSetup(long userId) {
		cache.delete(ENROLL_PREFIX + userId);
	}

	/** What {@link #prepareSetup} left to scan. */
	public Enrollment enrollment(long userId, String accountEmail) {
		String secret = Base32.encode(cipher.decrypt(requirePendingSecret(userId), pendingContext(userId)));
		return new Enrollment(secret, Totp.otpauthUri(properties.issuer(), accountEmail, secret), accountEmail);
	}

	/**
	 * Turns two-factor on once the user proved their app shows the right codes. Returns the backup
	 * codes, shown to the user this once.
	 */
	@Transactional
	public List<String> enable(long userId, String code) {
		if (twoFactors.existsById(userId)) {
			throw new TwoFactorStateException("TWO_FACTOR_ALREADY_ENABLED", "Two-factor sign-in is already set up.");
		}
		byte[] secret = cipher.decrypt(requirePendingSecret(userId), pendingContext(userId));
		long step = Totp.matchingStep(secret, code, Totp.stepAt(clock.instant()));
		if (step < 0) {
			throw new InvalidOtpException(WRONG_CODE);
		}
		twoFactors.save(new UserTwoFactor(userId, cipher.encrypt(secret, storedContext(userId)), clock.instant(), step));
		List<String> codes = replaceBackupCodes(userId);
		forgetSetup(userId);
		return codes;
	}

	/** Settings: start setting up two-factor (only where it is optional, or after it was reset). */
	public Enrollment startEnrollment(long userId, String accountEmail) {
		if (twoFactors.existsById(userId)) {
			throw new TwoFactorStateException("TWO_FACTOR_ALREADY_ENABLED", "Two-factor sign-in is already set up.");
		}
		prepareSetup(userId);
		return enrollment(userId, accountEmail);
	}

	private Optional<String> pendingSecret(long userId) {
		return cache.get(ENROLL_PREFIX + userId).map(Object::toString);
	}

	private String requirePendingSecret(long userId) {
		return pendingSecret(userId).orElseThrow(() -> new TwoFactorStateException(
				"TWO_FACTOR_SETUP_EXPIRED", "Setup took too long. Start again to get a new QR code."));
	}

	// ------------------------------------------------------------------ checking codes

	/** Throws InvalidOtpException for a wrong, reused or unknown code; TooManyRequests past the limit. */
	@Transactional
	public void verify(long userId, Method method, String code) {
		countAttempt(userId);
		boolean accepted = method == Method.BACKUP_CODE ? useBackupCode(userId, code) : useTotp(userId, code);
		if (!accepted) {
			throw new InvalidOtpException(method == Method.BACKUP_CODE
					? "That backup code didn't work. Each code works once."
					: WRONG_CODE);
		}
		rateLimiter.reset(ATTEMPTS_KEY + userId);
	}

	private boolean useTotp(long userId, String code) {
		UserTwoFactor twoFactor = twoFactors.findForUpdate(userId).orElse(null);
		if (twoFactor == null) {
			return false;
		}
		byte[] secret = cipher.decrypt(twoFactor.getSecretCiphertext(), storedContext(userId));
		long step = Totp.matchingStep(secret, code, Totp.stepAt(clock.instant()));
		if (step < 0 || step <= twoFactor.getLastUsedStep()) {
			return false; // wrong, or already used (a replayed code)
		}
		twoFactor.setLastUsedStep(step);
		return true;
	}

	private boolean useBackupCode(long userId, String code) {
		if (!BackupCodes.looksLikeBackupCode(code) || !twoFactors.existsById(userId)) {
			return false;
		}
		return backupCodes.markUsed(userId, BackupCodes.hash(userId, code), clock.instant()) == 1;
	}

	// ------------------------------------------------------------------ settings

	@Transactional
	public List<String> regenerateBackupCodes(long userId, String code) {
		requireEnabled(userId);
		verify(userId, Method.TOTP, code);
		return replaceBackupCodes(userId);
	}

	/** Only where two-factor is optional. Also forgets every trusted browser. */
	@Transactional
	public void disable(long userId, String code) {
		if (properties.required()) {
			throw new TwoFactorStateException("TWO_FACTOR_REQUIRED", "Two-factor sign-in is required for every account.");
		}
		requireEnabled(userId);
		verify(userId, Method.TOTP, code);
		twoFactors.deleteById(userId);
		backupCodes.deleteAllOfUser(userId);
		trustedDevices.forgetAll(userId);
	}

	private void requireEnabled(long userId) {
		if (!twoFactors.existsById(userId)) {
			throw new TwoFactorStateException("TWO_FACTOR_NOT_ENABLED", "Two-factor sign-in is not set up.");
		}
	}

	private List<String> replaceBackupCodes(long userId) {
		backupCodes.deleteAllOfUser(userId);
		List<String> codes = BackupCodes.generate(properties.backupCodes(), random);
		Instant now = clock.instant();
		backupCodes.saveAll(codes.stream().map(c -> new BackupCode(userId, BackupCodes.hash(userId, c), now)).toList());
		return codes;
	}

	private void countAttempt(long userId) {
		Decision attempt = rateLimiter.tryAcquire(ATTEMPTS_KEY + userId, properties.verifyAttempts(),
				properties.verifyWindow());
		if (!attempt.allowed()) {
			Duration wait = attempt.retryAfter();
			throw new TooManyRequestsException("Too many incorrect codes. Wait a few minutes, then sign in again.", wait);
		}
	}

	private static String pendingContext(long userId) {
		return "totp-pending:" + userId;
	}

	private static String storedContext(long userId) {
		return "totp:" + userId;
	}
}
