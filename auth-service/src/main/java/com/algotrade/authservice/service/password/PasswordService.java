package com.algotrade.authservice.service.password;

import java.time.Clock;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.authservice.entity.PasswordHistoryEntry;
import com.algotrade.authservice.entity.User;
import com.algotrade.authservice.exception.PasswordReusedException;
import com.algotrade.authservice.repository.PasswordHistoryRepository;
import com.algotrade.authservice.repository.UserRepository;

/**
 * Setting and keeping passwords: the rules ({@link PasswordPolicy}), Argon2id hashing, and the
 * history that stops a reset from reusing one of the last {@value #HISTORY} passwords.
 */
@Service
public class PasswordService {

	public static final int HISTORY = 5;

	private final UserRepository users;
	private final PasswordHistoryRepository history;
	private final PasswordEncoder encoder;
	private final PasswordPolicy policy;
	private final Clock clock;

	@Autowired
	public PasswordService(UserRepository users, PasswordHistoryRepository history, PasswordEncoder encoder,
			PasswordPolicy policy) {
		this(users, history, encoder, policy, Clock.systemUTC());
	}

	PasswordService(UserRepository users, PasswordHistoryRepository history, PasswordEncoder encoder,
			PasswordPolicy policy, Clock clock) {
		this.users = users;
		this.history = history;
		this.encoder = encoder;
		this.policy = policy;
		this.clock = clock;
	}

	/** Checks the rules and hashes the password of a new account. */
	public String hashNew(String rawPassword) {
		policy.check(rawPassword);
		return encoder.encode(rawPassword);
	}

	/** The first entry of a new account's history. */
	@Transactional
	public void recordInitial(long userId, String hash) {
		history.save(new PasswordHistoryEntry(userId, hash, clock.instant()));
	}

	/** A reset: rules, not reused, then stored and added to the history. */
	@Transactional
	public void change(User user, String rawPassword) {
		policy.check(rawPassword);
		if (wasUsed(user, rawPassword)) {
			throw new PasswordReusedException();
		}
		String hash = encoder.encode(rawPassword);
		user.setPassword(hash);
		user.setPasswordChangedAt(clock.instant());
		users.save(user);
		history.save(new PasswordHistoryEntry(user.getId(), hash, clock.instant()));
		history.keepNewest(user.getId(), HISTORY);
	}

	/** After a correct password: an older hash format (bcrypt) is replaced by Argon2id. */
	@Transactional
	public void upgradeIfNeeded(User user, String rawPassword) {
		if (encoder.upgradeEncoding(user.getPassword())) {
			user.setPassword(encoder.encode(rawPassword));
			users.save(user);
		}
	}

	private boolean wasUsed(User user, String rawPassword) {
		if (encoder.matches(rawPassword, user.getPassword())) {
			return true;
		}
		return history.findTop5ByUserIdOrderByCreatedAtDescIdDesc(user.getId()).stream()
				.anyMatch(entry -> encoder.matches(rawPassword, entry.getPasswordHash()));
	}
}
