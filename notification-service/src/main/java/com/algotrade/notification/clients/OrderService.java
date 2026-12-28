package com.algotrade.notification.clients;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.algotrade.notification.config.NotificationProperties;
import com.algotrade.security.internal.InternalClients;

/** What happened in trading, from order-service's internal API. A failed call throws; the caller's next round asks again. */
@Component
public class OrderService {

	private final RestClient rest;

	OrderService(NotificationProperties properties) {
		NotificationProperties.Services services = properties.services();
		this.rest = InternalClients.create(services.orderServiceUrl(), services.internalApiKey(), services.connectTimeout(),
				services.readTimeout(), "Reading trades from order-service");
	}

	/** The audit of everyone who traded in these days. */
	public List<Audit> audits(TradingMode mode, LocalDate from, LocalDate to) {
		return rest.get().uri(u -> u.path("/internal/v1/audits").queryParam("mode", mode).queryParam("from", from)
				.queryParam("to", to).build()).retrieve().body(new ParameterizedTypeReference<List<Audit>>() {});
	}

	/** @param after the last {@link JournalPage#next}; null: only where the journal ends now */
	public JournalPage journal(TradingMode mode, Set<String> types, Long after) {
		return rest.get().uri(u -> {
			u.path("/internal/v1/journal").queryParam("mode", mode).queryParam("type", types);
			return (after == null ? u : u.queryParam("after", after)).build();
		}).retrieve().body(JournalPage.class);
	}

	/** @param after the last {@link PriceAlertPage#next}; null: only where they end now */
	public PriceAlertPage priceAlerts(TradingMode mode, Long after) {
		return rest.get().uri(u -> {
			u.path("/internal/v1/price-alerts").queryParam("mode", mode);
			return (after == null ? u : u.queryParam("after", after)).build();
		}).retrieve().body(PriceAlertPage.class);
	}
}
