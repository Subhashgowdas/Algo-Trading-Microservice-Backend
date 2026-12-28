package com.algotrade.authservice.service.password;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.authservice.entity.RevokeReason;
import com.algotrade.authservice.entity.User;
import com.algotrade.authservice.exception.InvalidOtpException;
import com.algotrade.authservice.exception.ResetTokenExpiredException;
import com.algotrade.authservice.repository.UserRepository;
import com.algotrade.authservice.service.email.AccountEmails;
import com.algotrade.authservice.service.otp.OtpService;
import com.algotrade.authservice.service.ratelimit.AbuseProtectionService;
import com.algotrade.authservice.service.token.RefreshTokenService;
import com.algotrade.authservice.service.twofactor.TrustedDeviceService;
import com.algotrade.authservice.service.twofactor.TwoFactorService;
import com.algotrade.authservice.util.OpaqueTokens;
import com.algotrade.common.cache.CacheService;

/**
 * Password reset in three steps: request a code (same answer whether or not the email has an
 * account), exchange the code for a short-lived reset token, then set the new password with it.
 * <pre>auth:reset:tk:{sha256(token)} = userId   (expires after {@value #TOKEN_MINUTES} minutes)</pre>
 * A reset signs out every session, forgets every trusted browser and a two-factor setup left halfway, clears the login lockout and
 * emails the owner.
 */
@Service
public class PasswordResetService {

	private static final String TOKEN_PREFIX = "auth:reset:tk:";
	static final int TOKEN_MINUTES = 15;

	public record ResetToken(String token, Instant expiresAt) {}

	private final UserRepository users;
	private final OtpService otp;
	private final PasswordService passwords;
	private final RefreshTokenService refreshTokens;
	private final TrustedDeviceService trustedDevices;
	private final TwoFactorService twoFactor;
	private final AbuseProtectionService abuseProtection;
	private final AccountEmails emails;
	private final CacheService cache;
	private final Clock clock;

	@Autowired
	public PasswordResetService(UserRepository users, OtpService otp, PasswordService passwords,
			RefreshTokenService refreshTokens, TrustedDeviceService trustedDevices, TwoFactorService twoFactor,
			AbuseProtectionService abuseProtection, AccountEmails emails, CacheService cache) {
		this(users, otp, passwords, refreshTokens, trustedDevices, twoFactor, abuseProtection, emails, cache, Clock.systemUTC());
	}

	PasswordResetService(UserRepository users, OtpService otp, PasswordService passwords,
			RefreshTokenService refreshTokens, TrustedDeviceService trustedDevices, TwoFactorService twoFactor,
			AbuseProtectionService abuseProtection, AccountEmails emails, CacheService cache, Clock clock) {
		this.users = users;
		this.otp = otp;
		this.passwords = passwords;
		this.refreshTokens = refreshTokens;
		this.trustedDevices = trustedDevices;
		this.twoFactor = twoFactor;
		this.abuseProtection = abuseProtection;
		this.emails = emails;
		this.cache = cache;
		this.clock = clock;
	}

	/** Sends a code if the email has an account; either way the caller sees the same result. */
	public void requestCode(String email) {
		if (users.existsByEmail(email)) {
			otp.sendResetToken(email);
		} else {
			otp.throttleResetSend(email);
		}
	}

	public ResetToken verifyCode(String email, String code) {
		if (!otp.verifyResetToken(email, code)) {
			throw new InvalidOtpException("That code is wrong or has expired.");
		}
		User user = users.findByEmail(email)
				.orElseThrow(() -> new InvalidOtpException("That code is wrong or has expired."));
		String token = OpaqueTokens.generate();
		Duration ttl = Duration.ofMinutes(TOKEN_MINUTES);
		cache.set(key(token), Long.toString(user.getId()), ttl.toSeconds(), TimeUnit.SECONDS);
		return new ResetToken(token, clock.instant().plus(ttl));
	}

	/**
	 * Sets the new password. The token stays valid when the password breaks a rule, so the user can
	 * try another one; it is used up on success.
	 */
	@Transactional
	public void reset(String token, String newPassword, String remoteAddr) {
		if (!OpaqueTokens.isWellFormed(token)) {
			throw new ResetTokenExpiredException();
		}
		long userId = cache.get(key(token)).map(Object::toString).map(Long::parseLong)
				.orElseThrow(ResetTokenExpiredException::new);
		User user = users.findById(userId).orElseThrow(ResetTokenExpiredException::new);

		passwords.change(user, newPassword);
		cache.delete(key(token));
		refreshTokens.revokeAllUserTokens(user, RevokeReason.PASSWORD_RESET);
		trustedDevices.forgetAll(userId);
		twoFactor.forgetSetup(userId);
		abuseProtection.recordLoginSuccess(user.getEmail(), remoteAddr);
		emails.passwordChanged(user.getEmail());
	}

	private static String key(String token) {
		return TOKEN_PREFIX + OpaqueTokens.sha256(token);
	}
}
