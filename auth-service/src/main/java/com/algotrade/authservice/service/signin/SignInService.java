package com.algotrade.authservice.service.signin;

import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;

import org.springframework.stereotype.Service;

import com.algotrade.authservice.entity.User;
import com.algotrade.authservice.exception.AccountLockedException;
import com.algotrade.authservice.exception.ChallengeExpiredException;
import com.algotrade.authservice.exception.LoginFailedException;
import com.algotrade.authservice.exception.TooManyRequestsException;
import com.algotrade.authservice.repository.UserRepository;
import com.algotrade.authservice.security.PasswordVerifier;
import com.algotrade.authservice.service.password.PasswordService;
import com.algotrade.authservice.service.ratelimit.AbuseProtectionService;
import com.algotrade.authservice.service.ratelimit.AbuseProtectionService.LoginFailure;
import com.algotrade.authservice.service.token.ClientInfo;
import com.algotrade.authservice.service.twofactor.LoginChallenges;
import com.algotrade.authservice.service.twofactor.LoginChallenges.Challenge;
import com.algotrade.authservice.service.twofactor.LoginChallenges.Purpose;
import com.algotrade.authservice.service.twofactor.TrustedDeviceService;
import com.algotrade.authservice.service.twofactor.TwoFactorService;
import com.algotrade.authservice.service.twofactor.TwoFactorService.Enrollment;
import com.algotrade.authservice.service.twofactor.TwoFactorService.Method;

/**
 * Who may get a session. A correct password alone is enough only when the user has no authenticator
 * and the platform does not require one, or on a browser they trusted. Otherwise the answer is a
 * challenge: enter a code ({@link Purpose#VERIFY}) or set up an authenticator first
 * ({@link Purpose#SETUP}). The controller turns {@link SignedIn} into tokens.
 */
@Service
public class SignInService {

	public sealed interface Outcome permits SignedIn, ChallengeIssued {}

	/** {@code trust}: a newly trusted browser's token, or null. */
	public record SignedIn(User user, TrustedDeviceService.Issued trust) implements Outcome {}

	public record ChallengeIssued(Purpose purpose, String token, Instant expiresAt) implements Outcome {}

	public record SetupDone(SignedIn signedIn, List<String> backupCodes) {}

	private final UserRepository users;
	private final PasswordVerifier passwordVerifier;
	private final PasswordService passwords;
	private final AbuseProtectionService abuseProtection;
	private final TwoFactorService twoFactor;
	private final TrustedDeviceService trustedDevices;
	private final LoginChallenges challenges;

	public SignInService(UserRepository users, PasswordVerifier passwordVerifier, PasswordService passwords,
			AbuseProtectionService abuseProtection, TwoFactorService twoFactor, TrustedDeviceService trustedDevices,
			LoginChallenges challenges) {
		this.users = users;
		this.passwordVerifier = passwordVerifier;
		this.passwords = passwords;
		this.abuseProtection = abuseProtection;
		this.twoFactor = twoFactor;
		this.trustedDevices = trustedDevices;
		this.challenges = challenges;
	}

	/** Step one: email and password (and the browser's trust token, if it has one). */
	public Outcome password(String email, String password, String trustToken, String remoteAddr) {
		abuseProtection.checkLoginAllowed(email, remoteAddr);

		User user = users.findByEmail(email).orElse(null);
		// Same hashing cost whether or not the account exists, so timing reveals nothing.
		if (!passwordVerifier.matches(password, user == null ? null : user.getPassword())) {
			LoginFailure failure = abuseProtection.recordLoginFailure(email, remoteAddr);
			if (failure.locked()) {
				throw new AccountLockedException(failure.lockedFor());
			}
			throw new LoginFailedException(failure.attemptsLeft());
		}
		abuseProtection.recordLoginSuccess(email, remoteAddr);
		passwords.upgradeIfNeeded(user, password);
		return afterPassword(user, trustToken);
	}

	/** What follows a proven password (also right after sign-up, where the email code proved the address). */
	public Outcome afterPassword(User user, String trustToken) {
		if (twoFactor.isEnabled(user.getId())) {
			if (trustToken != null && trustedDevices.isTrusted(user.getId(), trustToken)) {
				return new SignedIn(user, null);
			}
			return challenge(user, Purpose.VERIFY);
		}
		if (twoFactor.isRequired()) {
			return challenge(user, Purpose.SETUP);
		}
		return new SignedIn(user, null);
	}

	/** Step two: a code from the authenticator app, or a backup code. */
	public SignedIn verify(String token, Method method, String code, boolean trustBrowser, ClientInfo client) {
		Challenge challenge = open(token, Purpose.VERIFY);
		User user = users.findById(challenge.userId()).orElseThrow(ChallengeExpiredException::new);
		guardRun(token, () -> twoFactor.verify(user.getId(), method, code));
		challenges.consume(token);
		return new SignedIn(user, trustBrowser ? trustedDevices.trust(user.getId(), client) : null);
	}

	/** Setup during sign-in: the secret and QR link to show. The same until the challenge ends. */
	public Enrollment setup(String token) {
		Challenge challenge = open(token, Purpose.SETUP);
		User user = users.findById(challenge.userId()).orElseThrow(ChallengeExpiredException::new);
		String pending = challenge.pendingSecret();
		if (pending == null) {
			pending = twoFactor.newPendingSecret(user.getId());
			challenges.attachPendingSecret(token, challenge, pending);
		}
		return twoFactor.enrollment(user.getId(), pending, user.getEmail());
	}

	/** The first code from the newly added app: two-factor is on, and the user is signed in. */
	public SetupDone confirmSetup(String token, String code, boolean trustBrowser, ClientInfo client) {
		Challenge challenge = open(token, Purpose.SETUP);
		if (challenge.pendingSecret() == null) {
			throw new ChallengeExpiredException(); // setup was never shown for this challenge
		}
		User user = users.findById(challenge.userId()).orElseThrow(ChallengeExpiredException::new);
		List<String> codes = guard(token, () -> twoFactor.enable(user.getId(), challenge.pendingSecret(), code));
		challenges.consume(token);
		return new SetupDone(new SignedIn(user, trustBrowser ? trustedDevices.trust(user.getId(), client) : null),
				codes);
	}

	private ChallengeIssued challenge(User user, Purpose purpose) {
		LoginChallenges.Issued issued = challenges.create(user.getId(), purpose);
		return new ChallengeIssued(purpose, issued.token(), issued.expiresAt());
	}

	private Challenge open(String token, Purpose purpose) {
		return challenges.find(token).filter(c -> c.purpose() == purpose).orElseThrow(ChallengeExpiredException::new);
	}

	/** Too many wrong codes end the sign-in attempt: the password has to be entered again. */
	private <T> T guard(String token, Supplier<T> step) {
		try {
			return step.get();
		} catch (TooManyRequestsException ex) {
			challenges.consume(token);
			throw ex;
		}
	}

	private void guardRun(String token, Runnable step) {
		guard(token, () -> {
			step.run();
			return null;
		});
	}
}
