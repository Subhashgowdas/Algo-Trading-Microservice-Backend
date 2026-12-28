package com.algotrade.authservice.service.password;

import org.springframework.stereotype.Service;

import com.algotrade.authservice.exception.WeakPasswordException;

/**
 * The rules every new password must meet. The web app shows the same list (packages/domain
 * PASSWORD_RULES), so the form and the server agree; only the last rule is checked here alone.
 * <ol>
 *   <li>at least {@value #MIN_LENGTH} characters (at most {@value #MAX_LENGTH})</li>
 *   <li>upper and lower case letters</li>
 *   <li>a number</li>
 *   <li>not common or easy to guess: zxcvbn score 3 or more. zxcvbn's dictionaries hold the most
 *       used passwords from public breaches, names and keyboard patterns.</li>
 * </ol>
 */
@Service
public class PasswordPolicy {

	public static final int MIN_LENGTH = 12;
	public static final int MAX_LENGTH = 128;

	private final PasswordStrengthService strength;

	public PasswordPolicy(PasswordStrengthService strength) {
		this.strength = strength;
	}

	/** Throws {@link WeakPasswordException} naming the first rule the password breaks. */
	public void check(String password) {
		String problem = firstProblem(password);
		if (problem != null) {
			throw new WeakPasswordException(problem);
		}
	}

	/** The first broken rule as a sentence for the user, or null. */
	public String firstProblem(String password) {
		if (password == null || password.codePointCount(0, password.length()) < MIN_LENGTH) {
			return "Use at least " + MIN_LENGTH + " characters.";
		}
		if (password.length() > MAX_LENGTH) {
			return "Use at most " + MAX_LENGTH + " characters.";
		}
		if (password.chars().noneMatch(Character::isUpperCase) || password.chars().noneMatch(Character::isLowerCase)) {
			return "Use both upper and lower case letters.";
		}
		if (password.chars().noneMatch(Character::isDigit)) {
			return "Add at least one number.";
		}
		if (!strength.isStrong(password)) {
			return "This password is too common or easy to guess. Try a longer phrase of unrelated words.";
		}
		return null;
	}
}
