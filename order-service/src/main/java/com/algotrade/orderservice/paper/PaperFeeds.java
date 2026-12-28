package com.algotrade.orderservice.paper;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.algotrade.orderservice.broker.BrokerProfile;
import com.algotrade.orderservice.broker.model.BrokerDataException;

/**
 * The live brokers paper trades on ({@code app.paper.price-feed}), asked in the order they are set, each with
 * the trader's <em>own</em> login to it: a trader logged in to any one of them has live paper prices.
 *
 * @param <T> what is asked: a broker's prices, or its account
 */
final class PaperFeeds<T> {

	/** An answer, and the code of the broker that gave it. */
	record Answer<R>(String brokerCode, R value) {}

	private final List<String> codes;
	private final Function<String, Optional<T>> feeds;

	/** @param feeds what is asked of a live broker, by its code; empty when it is not switched on here */
	PaperFeeds(PaperProperties properties, Function<String, Optional<T>> feeds) {
		this.codes = properties.feedCodes();
		this.feeds = feeds;
	}

	/** One of them is switched on here. */
	boolean any() {
		return codes.stream().anyMatch(code -> feeds.apply(code).isPresent());
	}

	/** The brokers set, as messages name them; empty when none is set. */
	String names() {
		return codes.stream().map(BrokerProfile::name).collect(Collectors.joining(" or "));
	}

	/**
	 * The first broker's answer; the next is asked when one has no login today or cannot answer.
	 *
	 * @return empty when none is switched on here
	 * @throws BrokerDataException the first broker's reason, when none of them answers
	 */
	<R> Optional<Answer<R>> ask(Function<T, R> question) {
		BrokerDataException why = null;
		for (String code : codes) {
			Optional<T> feed = feeds.apply(code);
			if (feed.isEmpty()) {
				continue;
			}
			try {
				return Optional.of(new Answer<>(code, question.apply(feed.get())));
			} catch (BrokerDataException e) {
				if (why == null) {
					why = e;
				}
			}
		}
		if (why != null) {
			throw why;
		}
		return Optional.empty();
	}
}
