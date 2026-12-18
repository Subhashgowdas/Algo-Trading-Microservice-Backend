package com.algotrade.email.template;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

/** Placeholders, escaping, strictness and caching (moved from auth-service's EmailTemplateServiceTest). */
class EmailTemplatesTest {

	private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-13T10:00:00Z"));
	private final Clock clock = new Clock() {
		@Override public ZoneId getZone() { return ZoneOffset.UTC; }
		@Override public Clock withZone(ZoneId zone) { return this; }
		@Override public Instant instant() { return now.get(); }
	};
	private final AtomicInteger reads = new AtomicInteger();
	private final AtomicReference<EmailTemplate> stored = new AtomicReference<>();
	private final EmailTemplates templates = new EmailTemplates(code -> {
		reads.incrementAndGet();
		return "REG_OTP".equals(code) ? Optional.ofNullable(stored.get()) : Optional.empty();
	}, Duration.ofMinutes(5), clock);

	@Test
	void fillsPlaceholdersInEveryPart() {
		stored.set(new EmailTemplate("Code {{ otp }}", "<h1>{{otp}}</h1><p>{{expiryMinutes}} minutes</p>", "Code {{otp}}"));

		var email = templates.render("REG_OTP", Map.of("otp", "123456", "expiryMinutes", 5));

		assertThat(email.subject()).isEqualTo("Code 123456");
		assertThat(email.html()).isEqualTo("<h1>123456</h1><p>5 minutes</p>");
		assertThat(email.text()).isEqualTo("Code 123456");
	}

	@Test
	void valuesAreHtmlEscapedInTheBody() {
		stored.set(new EmailTemplate("Hi", "<p>{{name}}</p>", null));

		var email = templates.render("REG_OTP", Map.of("name", "<script>alert('x')</script> & \"co\""));

		assertThat(email.html()).isEqualTo("<p>&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt; &amp; &quot;co&quot;</p>");
		assertThat(email.text()).isNull();
	}

	@Test
	void subjectValuesCannotAddMailHeaders() {
		stored.set(new EmailTemplate("Code {{otp}}", "body", null));

		var email = templates.render("REG_OTP", Map.of("otp", "1\r\nBcc: attacker@example.com"));

		assertThat(email.subject()).doesNotContain("\r").doesNotContain("\n");
	}

	@Test
	void expressionsAreNotEvaluated() {
		stored.set(new EmailTemplate("Hi", "<p>${T(java.lang.Runtime).getRuntime()} {{otp}}</p>", null));

		assertThat(templates.render("REG_OTP", Map.of("otp", "1")).html())
				.isEqualTo("<p>${T(java.lang.Runtime).getRuntime()} 1</p>");
	}

	@Test
	void aMissingValueOrABrokenTemplateFailsBeforeSending() {
		stored.set(new EmailTemplate("Hi", "<p>{{otp}}</p>", null));
		assertThatThrownBy(() -> templates.render("REG_OTP", Map.of())).isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("otp");

		now.set(now.get().plus(Duration.ofMinutes(6)));
		stored.set(new EmailTemplate("Hi", "<p>{{otp</p>", null));
		assertThatThrownBy(() -> templates.render("REG_OTP", Map.of("otp", "1"))).isInstanceOf(IllegalArgumentException.class);

		assertThatThrownBy(() -> templates.render("NOPE", Map.of())).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void aTemplateIsReadOncePerCacheLifetime() {
		stored.set(new EmailTemplate("Hi", "{{otp}}", null));

		templates.render("REG_OTP", Map.of("otp", "1"));
		templates.render("REG_OTP", Map.of("otp", "2"));
		assertThat(reads).hasValue(1);

		now.set(now.get().plus(Duration.ofMinutes(6)));
		templates.render("REG_OTP", Map.of("otp", "3"));
		assertThat(reads).hasValue(2);
	}

	@Test
	void classpathTemplatesTakeTheSubjectFromTheTitle() {
		var source = new ClasspathEmailTemplateSource(getClass().getClassLoader(), "email-templates");
		var classpath = new EmailTemplates(source, Duration.ofMinutes(5), clock);

		var email = classpath.render("WELCOME", Map.of("name", "Asha"));

		assertThat(email.subject()).isEqualTo("Welcome, Asha");
		assertThat(email.html()).contains("<p>Hello Asha</p>");
		assertThat(source.find("../secrets")).isEmpty();
	}

	@Test
	void plainTextKeepsLinesAndDecodesEntities() {
		assertThat(PlainText.of("<head><title>t</title></head><h1>Code</h1><p>123&nbsp;456 &amp; more</p>"))
				.isEqualTo("Code\n123 456 & more");
	}
}
