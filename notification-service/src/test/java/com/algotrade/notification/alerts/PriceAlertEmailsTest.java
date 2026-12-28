package com.algotrade.notification.alerts;

import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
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

/** Crossed price alerts, from order-service to the email. */
class PriceAlertEmailsTest extends NotificationTest {

	private static final String LINES = """
			{"id":41,"userId":7,"alertId":3,"brokerCode":"PAPER","instrument":"NSE:NIFTY 50","price":125000,"lastPrice":125004.35,
			 "rising":true,"at":"2026-12-24T04:30:00Z"},
			{"id":42,"userId":7,"alertId":4,"brokerCode":"PAPER","instrument":"NSE:INFY","price":1500.0000,"lastPrice":1499.5,
			 "rising":false,"at":"2026-12-24T04:30:01Z"}""";

	@Autowired private PriceAlertEmails alerts;
	@Autowired private EmailWorker worker;

	@BeforeEach
	void theyEndAt40() {
		SERVICES.stubFor(crossed("LIVE").willReturn(okJson("{\"lines\":[],\"next\":0}")));
		SERVICES.stubFor(crossed("PAPER").withQueryParam("after", absent()).willReturn(okJson("{\"lines\":[],\"next\":40}")));
		SERVICES.stubFor(crossed("PAPER").withQueryParam("after", equalTo("40")).willReturn(okJson("{\"lines\":[" + LINES + "],\"next\":42}")));
		SERVICES.stubFor(crossed("PAPER").withQueryParam("after", equalTo("42")).willReturn(okJson("{\"lines\":[],\"next\":42}")));
	}

	@Test
	void eachCrossingIsOneEmailSentOnce() {
		alerts.check();
		alerts.check();
		worker.sendDue();

		assertThat(mail.received).extracting(EmailMessage::subject)
				.containsExactlyInAnyOrder("Paper: NSE:NIFTY 50 crossed 1,25,000.00", "Paper: NSE:INFY crossed 1,500.00");
		EmailMessage infy = mail.received.stream().filter(m -> m.subject().contains("INFY")).findFirst().orElseThrow();
		assertThat(PlainText.of(infy.html())).contains("PAPER TRADING", "Now below your price: 1,499.50 24 Dec, 10:00:01",
				"The alert is off now.");
	}

	private static MappingBuilder crossed(String mode) {
		return get(urlPathEqualTo("/internal/v1/price-alerts")).withQueryParam("mode", equalTo(mode));
	}
}
