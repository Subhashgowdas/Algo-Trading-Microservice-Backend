package com.algotrade.authservice.service.otp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.algotrade.authservice.util.EmailAddresses;
import com.algotrade.authservice.auth.config.AbuseProtectionProperties;
import com.algotrade.authservice.auth.config.OtpProperties;
import com.algotrade.authservice.exception.TooManyRequestsException;
import com.algotrade.email.EmailMessage;
import com.algotrade.email.EmailSender;
import com.algotrade.email.RenderedEmail;
import com.algotrade.email.template.EmailTemplates;
import com.algotrade.authservice.service.ratelimit.RateLimiter;
import com.algotrade.authservice.service.ratelimit.RateLimiter.Decision;
import com.algotrade.common.cache.CacheKeyPrefix;
import com.algotrade.common.cache.CacheService;

/**
 * Registration and password-reset codes.
 *
 * <ul>
 *   <li>Sending is limited per email (atomic Redis counter).</li>
 *   <li>Checking is limited to {@code app.security.abuse.code-verify-attempts} per email and
 *       purpose per window. Requesting a new code does not reset that count, so a 6-digit
 *       code can't be guessed by cycling codes. When the limit is hit the current code is
 *       deleted.</li>
 *   <li>Codes are stored as a SHA-256 hash and compared in constant time.</li>
 *   <li>Sending returns only after the mail server accepted the email. If it was not sent, the
 *       new code is deleted and the request fails (503 EMAIL_UNAVAILABLE).</li>
 * </ul>
 * These checks fail closed: if Redis is down there is no code to check anyway.
 * <p>
 * Redis keys name the email by {@link EmailAddresses#fingerprint}, never the address itself.
 */
@Service
public class OtpServiceImpl implements OtpService {

	private static final Logger log = LoggerFactory.getLogger(OtpServiceImpl.class);
	private static final String ACCOUNT_EXISTS_TEMPLATE = "ACCOUNT_EXISTS";

	private enum Purpose {
		REGISTRATION("reg", CacheKeyPrefix.AUTH_OTP, "REG_OTP", "otp"),
		PASSWORD_RESET("reset", CacheKeyPrefix.AUTH_RESET_OTP, "RESET_PWD", "token");

		final String id;
		final String storePrefix;
		final String template;
		final String templateVariable;

		Purpose(String id, String storePrefix, String template, String templateVariable) {
			this.id = id;
			this.storePrefix = storePrefix;
			this.template = template;
			this.templateVariable = templateVariable;
		}
	}

	private final CacheService cacheService;
	private final OtpGenerator otpGenerator;
	private final EmailSender emailSender;
	private final RateLimiter rateLimiter;
	private final OtpProperties otpProperties;
	private final AbuseProtectionProperties abuseLimits;
	private final EmailTemplates emailTemplates;

	public OtpServiceImpl(CacheService cacheService,
			OtpGenerator otpGenerator,
			EmailSender emailSender,
			RateLimiter rateLimiter,
			OtpProperties otpProperties,
			AbuseProtectionProperties abuseLimits,
			EmailTemplates emailTemplates) {
		this.cacheService = cacheService;
		this.otpGenerator = otpGenerator;
		this.emailSender = emailSender;
		this.rateLimiter = rateLimiter;
		this.otpProperties = otpProperties;
		this.abuseLimits = abuseLimits;
		this.emailTemplates = emailTemplates;
	}

	@Override
	public void sendOtp(String email) {
		throttle(Purpose.REGISTRATION, email);
		send(Purpose.REGISTRATION, email, Duration.ofSeconds(otpProperties.getTtlSeconds()));
	}

	@Override
	public boolean verifyOtp(String email, String otp) {
		return verify(Purpose.REGISTRATION, email, otp);
	}

	@Override
	public void sendAccountExistsNotice(String email) {
		throttle(Purpose.REGISTRATION, email); // the same counter as a code, so both answer alike
		emailSender.send(EmailMessage.of(email, emailTemplates.render(ACCOUNT_EXISTS_TEMPLATE, Map.of()),
				ACCOUNT_EXISTS_TEMPLATE));
	}

	@Override
	public void throttleRegistrationSend(String email) {
		throttle(Purpose.REGISTRATION, email);
	}

	@Override
	public void sendResetToken(String email) {
		throttle(Purpose.PASSWORD_RESET, email);
		send(Purpose.PASSWORD_RESET, email, Duration.ofSeconds(otpProperties.getResetTokenTtlSeconds()));
	}

	@Override
	public boolean verifyResetToken(String email, String token) {
		return verify(Purpose.PASSWORD_RESET, email, token);
	}

	@Override
	public void throttleResetSend(String email) {
		throttle(Purpose.PASSWORD_RESET, email);
	}

	/** Counts one email against the per-email send limit of the purpose; throws past it. */
	private void throttle(Purpose purpose, String email) {
		boolean registration = purpose == Purpose.REGISTRATION;
		int maxSends = registration ? otpProperties.getMaxAttempts() : otpProperties.getResetTokenMaxAttempts();
		Duration window = Duration.ofSeconds(registration ? otpProperties.getSendWindowSeconds()
				: otpProperties.getResetTokenSendWindowSeconds());
		String key = EmailAddresses.fingerprint(normalize(email));
		Decision sends = rateLimiter.tryAcquire("code-send:" + purpose.id + ":" + key, maxSends, window);
		if (!sends.allowed()) {
			throw new TooManyRequestsException("Too many codes requested. Please wait before trying again.",
					sends.retryAfter());
		}
	}

	private void send(Purpose purpose, String email, Duration codeTtl) {
		String normalized = normalize(email);
		String key = EmailAddresses.fingerprint(normalized);

		String code = otpGenerator.generate(otpProperties.getLength());
		RenderedEmail rendered = emailTemplates.render(purpose.template, Map.of(
				purpose.templateVariable, code,
				"expiryMinutes", codeTtl.toMinutes()));

		// Stored before sending, so the code works the moment the email arrives.
		String storeKey = purpose.storePrefix + key;
		cacheService.set(storeKey, hash(normalized, code), codeTtl.toSeconds(), TimeUnit.SECONDS);
		try {
			emailSender.send(EmailMessage.of(email, rendered, purpose.template));
		} catch (RuntimeException ex) {
			discardUndeliveredCode(storeKey, ex);
			throw ex;
		}
	}

	/** A code the user never received must not stay valid. */
	private void discardUndeliveredCode(String storeKey, RuntimeException sendFailure) {
		try {
			cacheService.delete(storeKey);
		} catch (RuntimeException ex) {
			sendFailure.addSuppressed(ex); // it still expires with its TTL
		}
	}

	private boolean verify(Purpose purpose, String email, String code) {
		String normalized = normalize(email);
		String key = EmailAddresses.fingerprint(normalized);
		String storeKey = purpose.storePrefix + key;

		Decision attempt = rateLimiter.tryAcquire("code-verify:" + purpose.id + ":" + key,
				abuseLimits.codeVerifyAttempts(), abuseLimits.codeVerifyWindow());
		if (!attempt.allowed()) {
			cacheService.delete(storeKey);
			log.warn("Verification code locked after too many attempts (purpose={})", purpose.id);
			throw new TooManyRequestsException("Too many incorrect codes. Request a new code later.",
					attempt.retryAfter());
		}

		String stored = cacheService.get(storeKey).map(Object::toString).orElse(null);
		if (stored == null || code == null) {
			return false;
		}
		boolean matches = MessageDigest.isEqual(
				stored.getBytes(StandardCharsets.US_ASCII),
				hash(normalized, code).getBytes(StandardCharsets.US_ASCII));
		if (matches) {
			cacheService.delete(storeKey);
			rateLimiter.reset("code-verify:" + purpose.id + ":" + key);
		}
		return matches;
	}

	private static String normalize(String email) {
		return email == null ? "" : EmailAddresses.normalize(email);
	}

	/** Bound to the email, so a stored hash is useless for any other account. */
	private static String hash(String normalizedEmail, String code) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			byte[] bytes = digest.digest((normalizedEmail + ':' + code.trim()).getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(bytes);
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 not available", ex);
		}
	}
}
