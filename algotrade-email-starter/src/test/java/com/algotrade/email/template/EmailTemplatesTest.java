package com.algotrade.email.template;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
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
	void aSectionRepeatsForEachRowWithTheValuesAroundItInReach() {
		var email = EmailTemplates.render(new EmailTemplate("{{count}} stocks",
				"<ul>{{#stocks}}<li>{{name}} {{currency}}{{pnl}}</li>{{/stocks}}</ul>",
				"""
				Stocks
				{{#stocks}}
				- {{name}}: {{pnl}}
				{{/stocks}}
				{{^stocks}}
				None.
				{{/stocks}}
				End"""),
				Map.of("count", 2, "currency", "Rs ", "stocks", List.of(Map.of("name", "M&M", "pnl", "10"),
						Map.of("name", "INFY", "pnl", "-5"))));

		assertThat(email.html()).isEqualTo("<ul><li>M&amp;M Rs 10</li><li>INFY Rs -5</li></ul>");
		assertThat(email.text()).isEqualTo("Stocks\n- M&M: 10\n- INFY: -5\nEnd");
	}

	@Test
	void aSectionShowsForYesAndItsOppositeForNoOrAnEmptyList() {
		var template = new EmailTemplate("x", "{{#up}}up{{/up}}{{^up}}down{{/up}} {{#rows}}{{a}}{{/rows}}{{^rows}}none{{/rows}}", null);

		assertThat(EmailTemplates.render(template, Map.of("up", true, "rows", List.of())).html()).isEqualTo("up none");
		assertThat(EmailTemplates.render(template, Map.of("up", false, "rows", List.of(Map.of("a", 1)))).html())
				.isEqualTo("down 1");
	}

	@Test
	void aBrokenOrUnknownSectionFailsBeforeSending() {
		for (String html : List.of("{{#a}}x", "x{{/a}}", "{{#a}}{{#b}}x{{/a}}{{/b}}")) {
			assertThatThrownBy(() -> EmailTemplates.check(new EmailTemplate("x", html, null)))
					.isInstanceOf(IllegalArgumentException.class);
		}
		assertThatThrownBy(() -> EmailTemplates.render(new EmailTemplate("x", "{{#a}}x{{/a}}", null), Map.of()))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("a");
		assertThatThrownBy(() -> EmailTemplates.render(new EmailTemplate("x", "{{#a}}x{{/a}}", null), Map.of("a", "text")))
				.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void aChangedTemplateIsReadAgainOnceForgotten() {
		stored.set(new EmailTemplate("Hi", "one", null));
		assertThat(templates.render("REG_OTP", Map.of()).html()).isEqualTo("one");
		stored.set(new EmailTemplate("Hi", "two", null));

		templates.forget("REG_OTP");

		assertThat(templates.render("REG_OTP", Map.of()).html()).isEqualTo("two");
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
