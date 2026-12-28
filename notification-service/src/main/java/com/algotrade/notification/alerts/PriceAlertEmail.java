package com.algotrade.notification.alerts;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.algotrade.email.template.EmailTemplateType;
import com.algotrade.notification.clients.PriceAlertPage.Told;
import com.algotrade.notification.clients.TradingMode;
import com.algotrade.notification.format.Text;
import com.algotrade.notification.preferences.UnsubscribeLinks;

/** A crossed price alert as the values its template shows. */
@Configuration
public class PriceAlertEmail {

	static final String TEMPLATE = "PRICE_ALERT";

	@Bean
	EmailTemplateType priceAlert() {
		Map<String, Object> sample = model(TradingMode.LIVE, ZoneId.of("Asia/Kolkata"), new Told(1, 1, "ZERODHA", "NSE:INFY",
				new BigDecimal("1500.00"), new BigDecimal("1500.35"), true, Instant.parse("2026-12-24T05:12:09Z")));
		sample.putAll(UnsubscribeLinks.EXAMPLE);
		return new EmailTemplateType(TEMPLATE, sample);
	}

	static Map<String, Object> model(TradingMode mode, ZoneId zone, Told told) {
		Map<String, Object> model = new HashMap<>();
		model.put("side", mode.label());
		model.put("paper", mode == TradingMode.PAPER);
		model.put("instrument", told.instrument());
		model.put("broker", Text.words(told.brokerCode()));
		model.put("price", Text.price(told.price()));
		model.put("lastPrice", Text.price(told.lastPrice()));
		model.put("direction", told.rising() ? "above" : "below");
		model.put("at", Text.time(told.at(), zone));
		return model;
	}
}
