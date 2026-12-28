package com.algotrade.notification;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.algotrade.email.EmailMessage;
import com.algotrade.email.EmailSender;
import com.algotrade.email.template.EmailTemplates;
import com.algotrade.security.internal.InternalHeaders;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;

/**
 * The whole service on a real PostgreSQL, with order-service and auth-service simulated, the time in the
 * test's hands and a mail provider that keeps what it is given. Jobs run when a test calls them.
 */
@SpringBootTest(properties = { "app.scheduling.enabled=false", "algotrade.email.mode=mock",
		"app.unsubscribe.public-url=https://api.example.com" })
@AutoConfigureMockMvc
@Import({ Tokens.Keys.class, NotificationTest.Fakes.class })
public abstract class NotificationTest {

	protected static final String KEY = "internal-key-for-tests-0123456789abcdef";
	protected static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
	/** Both other services. */
	protected static final WireMockServer SERVICES = new WireMockServer(WireMockConfiguration.options().dynamicPort());

	@Autowired protected JdbcClient jdbc;
	@Autowired protected MockMvc mvc;
	@Autowired protected MovedClock clock;
	@Autowired protected MailBox mail;
	@Autowired private EmailTemplates templates;

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		if (!SERVICES.isRunning()) {
			SERVICES.start();
		}
		Database.properties(registry);
		registry.add("app.services.order-service-url", SERVICES::baseUrl);
		registry.add("app.services.auth-service-url", SERVICES::baseUrl);
		registry.add("INTERNAL_API_KEY", () -> KEY);
	}

	@BeforeEach
	void clean() {
		Database.asDelivered();
		List.of("DAILY_AUDIT", "WEEKLY_AUDIT", "GTT_ALERT", "PRICE_ALERT").forEach(templates::forget);
		SERVICES.resetAll();
		user(7, "owner@example.com");
		mail.reset();
		clock.set("2026-12-24T10:00:00");
	}

	protected static void user(long id, String email) {
		SERVICES.stubFor(get(urlPathEqualTo("/internal/v1/users/" + id + "/contact"))
				.withHeader(InternalHeaders.INTERNAL_KEY, equalTo(KEY))
				.willReturn(email == null ? aResponse().withStatus(204) : okJson("{\"userId\":" + id + ",\"email\":\"" + email + "\"}")));
	}

	/** Moved by hand, in Indian time. */
	public static class MovedClock extends Clock {

		private volatile Instant now = Instant.EPOCH;

		public void set(String indianTime) {
			now = java.time.LocalDateTime.parse(indianTime).atZone(INDIA).toInstant();
		}

		public void add(java.time.Duration time) {
			now = now.plus(time);
		}

		@Override
		public ZoneId getZone() {
			return INDIA;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return Clock.fixed(now, zone);
		}

		@Override
		public Instant instant() {
			return now;
		}
	}

	/** A mail provider that keeps the emails, or fails on request. */
	public static class MailBox implements EmailSender {

		public final List<EmailMessage> received = new CopyOnWriteArrayList<>();
		public volatile RuntimeException failure;

		@Override
		public String send(EmailMessage message) {
			if (failure != null) {
				throw failure;
			}
			received.add(message);
			return "test";
		}

		void reset() {
			received.clear();
			failure = null;
		}
	}

	@TestConfiguration
	static class Fakes {

		@Bean
		@Primary
		MovedClock movedClock() {
			return new MovedClock();
		}

		@Bean
		MailBox mailBox() {
			return new MailBox();
		}
	}
}
