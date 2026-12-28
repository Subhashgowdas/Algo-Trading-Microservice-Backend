package com.algotrade.orderservice.market;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code app.market.*}: prices for the screens.
 *
 * @param maxInstruments the most one price call takes; a whole watchlist and a few indices fit
 */
@ConfigurationProperties("app.market")
public record MarketProperties(@DefaultValue("300") int maxInstruments) {}
