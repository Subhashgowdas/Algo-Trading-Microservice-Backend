package com.algotrade.notification.alerts;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.algotrade.email.template.EmailTemplateType;
import com.algotrade.notification.clients.JournalPage.Line;
import com.algotrade.notification.clients.TradingMode;
import com.algotrade.notification.format.Text;
import com.algotrade.notification.preferences.UnsubscribeLinks;

/** Journal lines about one plan as the values an alert's template shows. */
@Configuration
public class AlertEmail {

	@Bean
	EmailTemplateType gttAlert() {
		ZoneId zone = ZoneId.of("Asia/Kolkata");
		Map<String, Object> sample = model(TradingMode.LIVE, zone, List.of(new Line(1, 1, 1042, "GTT_TRIGGERED",
				"The GTT fired at 1480.00 and placed STOP SELL 10 LIMIT 1472.60 as 261224000123456.",
				Instant.parse("2026-12-24T05:12:09Z"), new BigDecimal("1480.00"), "ZERODHA", "NSE:INFY", "LONG", 10)));
		sample.putAll(UnsubscribeLinks.EXAMPLE);
		return new EmailTemplateType("GTT_ALERT", sample);
	}

	/** @param lines about one plan, the oldest first; the email is titled after the last one */
	static Map<String, Object> model(TradingMode mode, ZoneId zone, List<Line> lines) {
		Line last = lines.getLast();
		Map<String, Object> model = new HashMap<>();
		model.put("side", mode.label());
		model.put("paper", mode == TradingMode.PAPER);
		model.put("title", Text.words(last.type()));
		model.put("instrument", last.instrument());
		model.put("broker", Text.words(last.brokerCode()));
		model.put("direction", Text.words(last.side()));
		model.put("quantity", last.quantity());
		model.put("planId", last.planId());
		model.put("events", lines.stream().map(line -> Map.of("event", Text.words(line.type()),
				"detail", line.detail() == null ? "" : line.detail(), "at", Text.time(line.at(), zone))).toList());
		return model;
	}
}
