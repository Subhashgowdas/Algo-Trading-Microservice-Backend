package com.algotrade.authservice.service.registration;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.authservice.entity.Role;
import com.algotrade.authservice.entity.User;
import com.algotrade.authservice.exception.EmailAlreadyExistsException;
import com.algotrade.authservice.exception.InvalidOtpException;
import com.algotrade.authservice.exception.RegistrationExpiredException;
import com.algotrade.authservice.repository.UserRepository;
import com.algotrade.authservice.service.access.AccessService;
import com.algotrade.authservice.service.otp.OtpService;
import com.algotrade.authservice.service.password.PasswordService;
import com.algotrade.authservice.service.token.ClientInfo;
import com.algotrade.authservice.util.EmailAddresses;
import com.algotrade.common.cache.CacheService;

/**
 * Sign-up in two steps: the form (email, password, consents), then the 6-digit code from the email.
 *
 * <p>The form's data waits in Redis until the code is confirmed, the password already hashed:
 * <pre>auth:reg:pending:{email fingerprint} = "1|passwordHash|roleCode|marketing 0/1|acceptedAtMillis"</pre>
 *
 * <p>Whether the email has an account is looked at before anything else: then sign-up stops
 * ({@link EmailAlreadyExistsException}), and its owner signs in. No password is compared here and no email sent, so
 * sign-up is never a second way in.
 */
@Service
public class RegistrationService {

	private static final String PENDING_PREFIX = "auth:reg:pending:";
	private static final String FORMAT_VERSION = "1";
	/** Long enough for a few resends of a 10-minute code. */
	static final Duration PENDING_TTL = Duration.ofMinutes(30);

	private record Pending(String passwordHash, String roleCode, boolean marketing, Instant acceptedAt) {}

	private final UserRepository users;
	private final OtpService otp;
	private final PasswordService passwords;
	private final AccessService access;
	private final ConsentService consents;
	private final CacheService cache;
	private final Clock clock;

	@Autowired
	public RegistrationService(UserRepository users, OtpService otp, PasswordService passwords, AccessService access,
			ConsentService consents, CacheService cache) {
		this(users, otp, passwords, access, consents, cache, Clock.systemUTC());
	}

	RegistrationService(UserRepository users, OtpService otp, PasswordService passwords, AccessService access,
			ConsentService consents, CacheService cache, Clock clock) {
		this.users = users;
		this.otp = otp;
		this.passwords = passwords;
		this.access = access;
		this.consents = consents;
		this.cache = cache;
		this.clock = clock;
	}

	/** @throws EmailAlreadyExistsException the email has an account, whatever its status */
	public void requireNew(String email) {
		if (users.existsByEmailInAnyStatus(email)) {
			throw new EmailAlreadyExistsException("This email already has an account. Sign in to continue.");
		}
	}

	/**
	 * Checks that the email is new, then the password rules and the role, and sends the code.
	 *
	 * @throws EmailAlreadyExistsException the email has an account
	 */
	public void start(String email, String rawPassword, String roleCode, boolean marketing) {
		requireNew(email);
		String hash = passwords.hashNew(rawPassword);
		Role role = access.signupRole(roleCode);
		cache.set(pendingKey(email), encode(new Pending(hash, role.getCode(), marketing, clock.instant())),
				PENDING_TTL.toSeconds(), TimeUnit.SECONDS);
		otp.sendOtp(email);
	}

	/** Another code for a pending sign-up. With none pending it only counts against the limit. */
	public void resend(String email) {
		Optional<Pending> pending = pending(email);
		if (pending.isEmpty()) {
			otp.throttleRegistrationSend(email);
			return;
		}
		cache.set(pendingKey(email), encode(pending.get()), PENDING_TTL.toSeconds(), TimeUnit.SECONDS);
		otp.sendOtp(email);
	}

	/** The code is right: creates the account with what the form held, and records the consents. */
	@Transactional
	public User complete(String email, String code, ClientInfo client) {
		if (!otp.verifyOtp(email, code)) {
			throw new InvalidOtpException("That code is wrong or has expired.");
		}
		Pending pending = pending(email).orElseThrow(RegistrationExpiredException::new);
		requireNew(email); // registered since the code was sent: the unique index would answer with a 500
		Role role = access.signupRole(pending.roleCode());
		User user = User.builder()
				.email(email)
				.password(pending.passwordHash())
				.roles(new HashSet<>(Set.of(role)))
				.build();
		users.save(user);
		passwords.recordInitial(user.getId(), pending.passwordHash());
		consents.recordSignup(user.getId(), pending.marketing(), pending.acceptedAt(), client);
		cache.delete(pendingKey(email));
		return user;
	}

	private Optional<Pending> pending(String email) {
		return cache.get(pendingKey(email)).map(Object::toString).flatMap(RegistrationService::decode);
	}

	private static String pendingKey(String email) {
		return PENDING_PREFIX + EmailAddresses.fingerprint(email);
	}

	private static String encode(Pending pending) {
		return String.join("|", FORMAT_VERSION, pending.passwordHash(),
				pending.roleCode() == null ? "" : pending.roleCode(), pending.marketing() ? "1" : "0",
				Long.toString(pending.acceptedAt().toEpochMilli()));
	}

	private static Optional<Pending> decode(String value) {
		String[] parts = value.split("\\|", -1);
		if (parts.length != 5 || !FORMAT_VERSION.equals(parts[0]) || parts[1].isEmpty()) {
			return Optional.empty();
		}
		try {
			return Optional.of(new Pending(parts[1], parts[2].isEmpty() ? null : parts[2], "1".equals(parts[3]),
					Instant.ofEpochMilli(Long.parseLong(parts[4]))));
		} catch (NumberFormatException ex) {
			return Optional.empty();
		}
	}
}
