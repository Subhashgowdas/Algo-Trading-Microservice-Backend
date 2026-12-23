package com.algotrade.authservice.service.password;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import com.algotrade.authservice.exception.WeakPasswordException;

/** The same rules as the web app's checklist (packages/domain PASSWORD_RULES). */
class PasswordPolicyTest {

	private final PasswordPolicy policy = new PasswordPolicy(new PasswordStrengthService());

	@Test
	void namesTheFirstBrokenRule() {
		assertThat(policy.firstProblem("Short1a")).contains("12 characters");
		assertThat(policy.firstProblem("alllowercase1234")).contains("upper and lower case");
		assertThat(policy.firstProblem("NoNumbersAtAllHere")).contains("number");
		assertThat(policy.firstProblem("Password1234")).contains("too common");
		assertThat(policy.firstProblem("A".repeat(64) + "a".repeat(64) + "1")).contains("at most 128");
	}

	@Test
	void acceptsALongUnguessablePassword() {
		assertThat(policy.firstProblem("Plan-before-trade9")).isNull();
		assertThat(policy.firstProblem("Tr4de with a written plan")).isNull();
	}

	@Test
	void checkThrowsWithTheSentence() {
		assertThatThrownBy(() -> policy.check("short"))
				.isInstanceOf(WeakPasswordException.class)
				.hasMessage("Use at least 12 characters.");
	}
}
