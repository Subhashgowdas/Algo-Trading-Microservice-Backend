package com.algotrade.orderservice.alerts;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code app.price-alerts.*}. How often prices are read is {@code check-every}, on {@link PriceAlertWatch#tick}.
 *
 * @param maxPerUser on each side
 * @param stillAfter an account whose watched prices have not moved for this long (a closed market, no broker login)
 *                   is read only every {@code stillEvery}
 */
@ConfigurationProperties("app.price-alerts")
public record PriceAlertProperties(@DefaultValue("100") int maxPerUser, @DefaultValue("1m") Duration stillAfter,
		@DefaultValue("15s") Duration stillEvery) {}
