package com.algotrade.authservice.service.password;

import org.springframework.stereotype.Service;

import com.nulabinc.zxcvbn.Zxcvbn;

/** Rejects guessable passwords: zxcvbn score 3 ("safely unguessable") or more is required. */
@Service
public class PasswordStrengthService {

	private static final int MIN_SCORE = 3;

	private final Zxcvbn zxcvbn = new Zxcvbn();

	public boolean isStrong(String password) {
		if (password == null || password.isBlank()) {
			return false;
		}
		return zxcvbn.measure(password).getScore() >= MIN_SCORE;
	}
}
