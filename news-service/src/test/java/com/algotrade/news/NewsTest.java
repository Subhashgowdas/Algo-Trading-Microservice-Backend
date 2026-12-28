package com.algotrade.news;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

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

import com.algotrade.news.sources.NewsCollector;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;

/**
 * The whole service on a real PostgreSQL, with every source simulated by the feeds in {@code test/resources/feeds}
 * (cut from the real ones) and the time in the test's hands. Sources are read when a test calls for it.
 */
@SpringBootTest(properties = { "app.scheduling.enabled=false", "app.marketaux.token=secret-key", "app.marketaux.per-day=4",
		"app.marketaux.from=07:00", "app.marketaux.until=23:00" })
@AutoConfigureMockMvc
@Import({ Tokens.Keys.class, NewsTest.Fakes.class })
public abstract class NewsTest {

	protected static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
	/** All sources. */
	protected static final WireMockServer WEB = new WireMockServer(WireMockConfiguration.options().dynamicPort());

	@Autowired protected JdbcClient jdbc;
	@Autowired protected MockMvc mvc;
	@Autowired protected MovedClock clock;
	@Autowired protected NewsCollector collector;

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		if (!WEB.isRunning()) {
			WEB.start();
		}
		Database.properties(registry);
		feed(registry, "app.feeds[0]", "rbi", "Reserve Bank of India", "ECONOMY", "15m");
		feed(registry, "app.feeds[1]", "sebi", "SEBI", "POLICY", "60m");
		registry.add("app.feeds[1].skip-links", () -> "/enforcement/recovery-proceedings/");
		registry.add("app.feeds[1].skip-titles", () -> "Appeal No.");
		for (String name : new String[] { "announcements", "results", "corporate-actions", "board-meetings", "companies" }) {
			registry.add("app.nse." + name + ".url", () -> WEB.baseUrl() + "/" + name);
		}
		registry.add("app.marketaux.url", () -> WEB.baseUrl() + "/marketaux");
	}

	private static void feed(DynamicPropertyRegistry registry, String at, String code, String publisher, String topic, String every) {
		registry.add(at + ".code", () -> code);
		registry.add(at + ".publisher", () -> publisher);
		registry.add(at + ".topic", () -> topic);
		registry.add(at + ".every", () -> every);
		registry.add(at + ".url", () -> WEB.baseUrl() + "/" + code);
	}

	@BeforeEach
	void clean() {
		Database.empty();
		WEB.resetAll();
		for (String name : new String[] { "rbi", "sebi", "announcements", "results", "corporate-actions", "board-meetings" }) {
			answers(name, 200, file(name + ".xml"));
		}
		answers("marketaux", 200, file("marketaux.json"));
		answers("companies", 200, file("companies.csv") + IntStream.range(0, 100)
				.mapToObj(i -> "FILLER" + i + ",Filler " + i + " Limited,EQ,01-JAN-2020,1,1,INE000000000,1\n").collect(Collectors.joining()));
		clock.set("2026-12-26T17:40:00");
	}

	protected static void answers(String path, int status, String body) {
		WEB.stubFor(get(urlPathEqualTo("/" + path)).willReturn(aResponse().withStatus(status)
				.withBody(body.getBytes(StandardCharsets.UTF_8))));
	}

	protected static String file(String name) {
		try {
			return Files.readString(Path.of("src/test/resources/feeds", name));
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** Moved by hand, in Indian time. */
	public static class MovedClock extends Clock {

		private volatile Instant now = Instant.EPOCH;

		public void set(String indianTime) {
			now = LocalDateTime.parse(indianTime).atZone(INDIA).toInstant();
		}

		public void add(Duration time) {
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

	@TestConfiguration
	static class Fakes {

		@Bean
		@Primary
		MovedClock movedClock() {
			return new MovedClock();
		}
	}
}
