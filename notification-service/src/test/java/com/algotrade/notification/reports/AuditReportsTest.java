package com.algotrade.notification.reports;

import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.serverError;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import com.algotrade.email.EmailMessage;
import com.algotrade.email.template.PlainText;
import com.algotrade.notification.NotificationTest;
import com.algotrade.notification.Tokens;
import com.algotrade.notification.outbox.EmailWorker;

/** The daily and weekly audits, from order-service's answer to the email. */
class AuditReportsTest extends NotificationTest {

	private static final String AUDITS = "/internal/v1/audits";

	@Autowired private AuditReports reports;
	@Autowired private EmailWorker worker;

	@BeforeEach
	void nothingTraded() {
		SERVICES.stubFor(get(urlPathEqualTo(AUDITS)).willReturn(okJson("[]")));
		user(8, "second@example.com");
	}

	@Test
	void eachTraderGetsTheAuditOfTheDayBeforeOnce() throws Exception {
		traded("LIVE", "2026-12-23", "2026-12-23");

		reports.sendDue();
		reports.sendDue();
		worker.sendDue();

		assertThat(mail.received).extracting(EmailMessage::to).containsExactlyInAnyOrder("owner@example.com", "second@example.com");
		EmailMessage email = to("owner@example.com");
		assertThat(email.subject()).isEqualTo("Live Daily audit, Wed 23 Dec 2026: +₹99,309.10");
		String text = PlainText.of(email.html());
		assertThat(text).contains("Trades closed 3", "Success rate 66.67 %", "Entries your rules refused 4",
				"Made on winning trades ₹1,25,000.00", "Lost on losing trades ₹25,000.00",
				"Result before (+5 % on invested) +₹1,00,000.00", "Broker and exchange charges ₹198.04", "Taxes ₹492.86",
				"Result after (+4.97 % on invested) +₹99,309.10", "The charges of 1 fills are not known yet",
				"To losing trades 20 %", "To taxes 0.39 %", "Kept 79.45 %",
				"Compared with Mon 21 Dec 2026", "Change +₹99,809.10 (+19961.82 %)",
				"NSE:INFY 2 / 0 +₹1,25,000.00 ₹400.90 +₹1,24,599.10", "Long 100 NSE:M&M ₹3,000.00 ₹2,750.00 Stop -₹25,000.00");
		assertThat(text).doesNotContain("PAPER", "{{");
		assertThat(email.headers()).containsKeys("List-Unsubscribe", "List-Unsubscribe-Post");
	}

	@Test
	void aDayWithOnlyAPurchaseLeavesOutWhatThereIsNot() throws Exception {
		traded("LIVE", "2026-12-23", "2026-12-23");
		reports.sendDue();
		worker.sendDue();

		assertThat(PlainText.of(to("second@example.com").html())).contains("Trades closed 0", "Success rate –", "NSE:SBIN 0 / 0")
				.doesNotContain("Where your winnings went", "Compared with", "Losing trades");
	}

	@Test
	void liveAndPaperDailyAndWeeklyAreSeparateReports() {
		reports.sendDue();

		for (String mode : List.of("LIVE", "PAPER")) {
			asked(mode, "2026-12-23", "2026-12-23");
			asked(mode, "2026-12-12", "2026-12-18");
		}
		assertThat(jdbc.sql("SELECT period || ' ' || mode || ' ' || from_date || ' ' || to_date || ' ' || emails FROM report_runs ORDER BY 1")
				.query(String.class).list()).containsExactly("DAILY LIVE 2026-12-23 2026-12-23 0", "DAILY PAPER 2026-12-23 2026-12-23 0",
						"WEEKLY LIVE 2026-12-12 2026-12-18 0", "WEEKLY PAPER 2026-12-12 2026-12-18 0");
		assertThat(mail.received).isEmpty();
	}

	@Test
	void daysMissedDuringADowntimeAreReportedTheOldestFirst() {
		reports.sendDue();
		SERVICES.resetRequests();

		clock.set("2026-12-26T07:45:00"); // Thursday's and Friday's are due; the week's only at 08:00
		SERVICES.stubFor(get(urlPathEqualTo(AUDITS)).willReturn(serverError()));
		reports.sendDue();
		assertThat(jdbc.sql("SELECT max(to_date)::text FROM report_runs WHERE period = 'DAILY'").query(String.class).single())
				.isEqualTo("2026-12-23");

		nothingTraded();
		reports.sendDue();
		assertThat(jdbc.sql("SELECT to_date::text FROM report_runs WHERE period = 'DAILY' AND mode = 'LIVE' ORDER BY to_date")
				.query(String.class).list()).containsExactly("2026-12-23", "2026-12-24", "2026-12-25");

		clock.set("2027-01-20T09:00:00"); // away for weeks: only the latest three days
		reports.sendDue();
		assertThat(jdbc.sql("SELECT to_date::text FROM report_runs WHERE period = 'DAILY' AND mode = 'LIVE' ORDER BY to_date")
				.query(String.class).list()).endsWith("2026-12-25", "2027-01-17", "2027-01-18", "2027-01-19");
	}

	@Test
	void anAdminSendsOneNowWithoutDisturbingTheScheduledOne() throws Exception {
		traded("LIVE", "2026-12-24", "2026-12-24");
		String request = "{\"period\":\"DAILY\",\"mode\":\"LIVE\",\"userId\":7}";

		mvc.perform(post("/api/admin/reports/send").header("Authorization", Tokens.bearer("profile"))
				.contentType(MediaType.APPLICATION_JSON).content(request)).andExpect(status().isForbidden());
		mvc.perform(post("/api/admin/reports/send").header("Authorization", Tokens.bearer("notifications:manage"))
				.contentType(MediaType.APPLICATION_JSON).content(request))
				.andExpect(status().isAccepted()).andExpect(jsonPath("$.emails").value(1));
		worker.sendDue();
		assertThat(mail.received).extracting(EmailMessage::to).containsExactly("owner@example.com");
		assertThat(jdbc.sql("SELECT count(*) FROM report_runs").query(Integer.class).single()).isZero();

		clock.add(Duration.ofMinutes(1));
		SERVICES.stubFor(get(urlPathEqualTo(AUDITS)).willReturn(serverError()));
		mvc.perform(post("/api/admin/reports/send").header("Authorization", Tokens.bearer("notifications:manage"))
				.contentType(MediaType.APPLICATION_JSON).content(request)).andExpect(status().isServiceUnavailable());
	}

	private EmailMessage to(String address) {
		return mail.received.stream().filter(m -> m.to().equals(address)).findFirst().orElseThrow();
	}

	private static void traded(String mode, String from, String to) throws IOException {
		try (InputStream json = AuditReportsTest.class.getResourceAsStream("/audits.json")) {
			SERVICES.stubFor(get(urlPathEqualTo(AUDITS)).withQueryParam("mode", equalTo(mode)).withQueryParam("from", equalTo(from))
					.withQueryParam("to", equalTo(to)).willReturn(okJson(new String(json.readAllBytes(), StandardCharsets.UTF_8))));
		}
	}

	private static void asked(String mode, String from, String to) {
		SERVICES.verify(1, getRequestedFor(anyUrl()).withQueryParam("mode", equalTo(mode)).withQueryParam("from", equalTo(from))
				.withQueryParam("to", equalTo(to)));
	}
}
