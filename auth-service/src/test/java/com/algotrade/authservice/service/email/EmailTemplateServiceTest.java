package com.algotrade.authservice.service.email;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import com.algotrade.authservice.entity.EmailTemplate;
import com.algotrade.authservice.entity.EntityStatus;
import com.algotrade.authservice.repository.EmailTemplateRepository;

/** The Thymeleaf replacement: placeholders, escaping, strictness and caching. */
class EmailTemplateServiceTest {

	private final EmailTemplateRepository repository = mock(EmailTemplateRepository.class);
	private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-06T10:00:00Z"));
	private final Clock clock = new Clock() {
		@Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
		@Override public Clock withZone(java.time.ZoneId zone) { return this; }
		@Override public Instant instant() { return now.get(); }
	};
	private final EmailTemplateService service = new EmailTemplateService(repository, Duration.ofMinutes(5), clock);

	@Test
	void fillsPlaceholdersInSubjectAndBody() {
		stub("Code {{ otp }}", "<h1>{{otp}}</h1><p>{{expiryMinutes}} minutes</p>");

		var email = service.render("REG_OTP", Map.of("otp", "123456", "expiryMinutes", 5));

		assertThat(email.subject()).isEqualTo("Code 123456");
		assertThat(email.body()).isEqualTo("<h1>123456</h1><p>5 minutes</p>");
	}

	@Test
	void valuesAreHtmlEscapedInTheBody() {
		stub("Hi", "<p>{{name}}</p>");

		var email = service.render("REG_OTP", Map.of("name", "<script>alert('x')</script> & \"co\""));

		assertThat(email.body())
				.isEqualTo("<p>&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt; &amp; &quot;co&quot;</p>");
	}

	@Test
	void subjectValuesCannotAddMailHeaders() {
		stub("Code {{otp}}", "body");

		var email = service.render("REG_OTP", Map.of("otp", "1\r\nBcc: attacker@example.com"));

		assertThat(email.subject()).doesNotContain("\r").doesNotContain("\n");
	}

	@Test
	void expressionsAreNotEvaluated() {
		stub("Hi", "<p>${T(java.lang.Runtime).getRuntime()} [[${otp}]] {{otp}}</p>");

		var email = service.render("REG_OTP", Map.of("otp", "1"));

		assertThat(email.body()).isEqualTo("<p>${T(java.lang.Runtime).getRuntime()} [[${otp}]] 1</p>");
	}

	@Test
	void missingValueFailsInsteadOfSendingABrokenEmail() {
		stub("Hi", "<p>{{otp}}</p>");

		assertThatThrownBy(() -> service.render("REG_OTP", Map.of()))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("otp");
	}

	@Test
	void malformedPlaceholderIsRejected() {
		stub("Hi", "<p>{{otp</p>");

		assertThatThrownBy(() -> service.render("REG_OTP", Map.of("otp", "1")))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void unknownTemplateIsRejected() {
		when(repository.findByCodeAndStatus(any(), any())).thenReturn(Optional.empty());

		assertThatThrownBy(() -> service.render("NOPE", Map.of())).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void templateIsCachedUntilTheTtlEnds() {
		stub("Hi", "{{otp}}");

		service.render("REG_OTP", Map.of("otp", "1"));
		service.render("REG_OTP", Map.of("otp", "2"));
		verify(repository, times(1)).findByCodeAndStatus("REG_OTP", EntityStatus.ACTIVE);

		now.set(now.get().plus(Duration.ofMinutes(6)));
		service.render("REG_OTP", Map.of("otp", "3"));
		verify(repository, times(2)).findByCodeAndStatus("REG_OTP", EntityStatus.ACTIVE);
	}

	private void stub(String subject, String body) {
		EmailTemplate template = new EmailTemplate();
		template.setCode("REG_OTP");
		template.setSubject(subject);
		template.setBody(body);
		when(repository.findByCodeAndStatus(eq("REG_OTP"), eq(EntityStatus.ACTIVE))).thenReturn(Optional.of(template));
	}
}
