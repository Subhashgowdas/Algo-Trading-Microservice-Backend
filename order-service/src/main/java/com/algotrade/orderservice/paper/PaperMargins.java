package com.algotrade.orderservice.paper;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.model.BasketMargin;
import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.MarginOrder;
import com.algotrade.orderservice.broker.port.BrokerAccount;

/**
 * What a paper order needs: the margin a broker paper trades on ({@link PaperFeeds}) would block for the
 * same order, read through that broker's {@link BrokerAccount} with the trader's <em>own</em> login,
 * as paper already does for prices and charge rates. Paper keeps no margin table of its own.
 */
@Component
public class PaperMargins {

	private final PaperFeeds<BrokerAccount> feeds;

	/** The feed broker is looked up when a margin is first asked for: it is a broker like paper itself. */
	@Autowired
	public PaperMargins(ObjectProvider<Broker> brokers, PaperProperties properties) {
		this(code -> brokers.orderedStream().filter(b -> b.code().equals(code)).map(Broker::account).findFirst(),
				properties);
	}

	/** @param feeds the account of a live broker by its code; empty when it is not switched on here */
	public PaperMargins(Function<String, Optional<BrokerAccount>> feeds, PaperProperties properties) {
		this.feeds = new PaperFeeds<>(properties, feeds);
	}

	/**
	 * The feed broker's margin for {@code order}; empty when paper has no feed switched on here, or the feed
	 * cannot price an order.
	 *
	 * @throws BrokerDataException when the feed cannot answer (NOT_LOGGED_IN: no login to it today)
	 */
	public Optional<BigDecimal> required(long userId, MarginOrder order) {
		return feeds.ask(feed -> feed.requiredMargin(userId, order)).flatMap(PaperFeeds.Answer::value);
	}

	/** The feed broker's margin for {@code orders} placed together, as {@link #required} gives one order's. */
	public Optional<BasketMargin> together(long userId, List<MarginOrder> orders) {
		return feeds.ask(feed -> feed.basketMargin(userId, orders)).flatMap(PaperFeeds.Answer::value);
	}
}
