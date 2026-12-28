package com.algotrade.notification.alerts;

import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.serverError;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.algotrade.email.EmailMessage;
import com.algotrade.email.template.PlainText;
import com.algotrade.notification.NotificationTest;
import com.algotrade.notification.outbox.EmailWorker;
import com.github.tomakehurst.wiremock.client.MappingBuilder;

/** GTT alerts, from order-service's journal to the email. */
class JournalAlertsTest extends NotificationTest {

	private static final String LINES = """
			{"id":101,"userId":7,"planId":12,"orderId":31,"type":"GTT_TRIGGERED","detail":"The GTT fired at 1480.",
			 "at":"2026-12-24T04:30:00Z","price":1480,"brokerCode":"ZERODHA","instrument":"NSE:INFY","side":"LONG","quantity":10},
			{"id":102,"userId":7,"planId":13,"orderId":null,"type":"GTT_REFUSED","detail":"Entry GTT was refused: <margin>",
			 "at":"2026-12-24T04:30:01Z","price":null,"brokerCode":"ZERODHA","instrument":"NSE:TCS","side":"SHORT","quantity":5},
			{"id":103,"userId":7,"planId":12,"orderId":31,"type":"STOP_UNFILLED","detail":"Closing at the current price.",
			 "at":"2026-12-24T04:30:20Z","price":null,"brokerCode":"ZERODHA","instrument":"NSE:INFY","side":"LONG","quantity":10}""";

	@Autowired private JournalAlerts alerts;
	@Autowired private EmailWorker worker;

	@BeforeEach
	void theJournalEndsAt100() {
		SERVICES.stubFor(journal("LIVE").withQueryParam("after", absent()).willReturn(okJson("{\"lines\":[],\"next\":100}")));
		SERVICES.stubFor(journal("LIVE").withQueryParam("after", equalTo("100")).willReturn(okJson("{\"lines\":[],\"next\":100}")));
		SERVICES.stubFor(journal("PAPER").willReturn(okJson("{\"lines\":[],\"next\":5}")));
	}

	@Test
	void whatHappenedBeforeTheFirstStartIsNotAlerted() {
		alerts.check();
		worker.sendDue();

		assertThat(mail.received).isEmpty();
		assertThat(jdbc.sql("SELECT template_code || ' ' || mode || ' ' || last_id FROM journal_cursors ORDER BY 1")
				.query(String.class).list()).containsExactly("GTT_ALERT LIVE 100", "GTT_ALERT PAPER 5");
		SERVICES.verify(getRequestedFor(urlPathEqualTo("/internal/v1/journal")).withQueryParam("type", equalTo("GTT_TRIGGERED"))
				.withQueryParam("type", equalTo("GTT_ORDER_REFUSED")));
	}

	@Test
	void linesAboutOnePlanMakeOneEmailSentOnce() {
		alerts.check();
		newLines();

		alerts.check();
		alerts.check();
		worker.sendDue();

		assertThat(mail.received).extracting(EmailMessage::subject).containsExactlyInAnyOrder("Live: Stop unfilled, NSE:INFY",
				"Live: GTT refused, NSE:TCS");
		EmailMessage infy = mail.received.stream().filter(m -> m.subject().endsWith("INFY")).findFirst().orElseThrow();
		assertThat(PlainText.of(infy.html())).contains("Long 10 NSE:INFY at Zerodha (trade 12)",
				"GTT triggered 24 Dec, 10:00:00\nThe GTT fired at 1480.", "Stop unfilled 24 Dec, 10:00:20\nClosing at the current price.");
		EmailMessage tcs = mail.received.stream().filter(m -> m.subject().endsWith("TCS")).findFirst().orElseThrow();
		assertThat(tcs.html()).contains("&lt;margin&gt;").doesNotContain("<margin>");
	}

	@Test
	void whatHappensWhileOrderServiceCannotBeReadIsAlertedAfterwards() {
		alerts.check();
		SERVICES.stubFor(journal("LIVE").willReturn(serverError()));
		alerts.check();
		alerts.check();
		newLines();
		alerts.check();
		worker.sendDue();

		assertThat(mail.received).hasSize(2);
	}

	private static void newLines() {
		SERVICES.stubFor(journal("LIVE").withQueryParam("after", equalTo("100")).willReturn(okJson("{\"lines\":[" + LINES + "],\"next\":140}")));
		SERVICES.stubFor(journal("LIVE").withQueryParam("after", equalTo("140")).willReturn(okJson("{\"lines\":[],\"next\":140}")));
	}

	private static MappingBuilder journal(String mode) {
		return get(urlPathEqualTo("/internal/v1/journal")).withQueryParam("mode", equalTo(mode));
	}
}
