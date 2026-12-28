package com.algotrade.orderservice.watchlist;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code app.watchlists.*}: how much a user may keep.
 *
 * @param maxInstruments on one list; no more than one price call takes ({@code app.market.max-instruments})
 * @param maxGroups      on one list
 */
@ConfigurationProperties("app.watchlists")
public record WatchlistProperties(@DefaultValue("20") int maxLists, @DefaultValue("250") int maxInstruments,
		@DefaultValue("20") int maxGroups) {}
