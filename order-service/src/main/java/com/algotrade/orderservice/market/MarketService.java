package com.algotrade.orderservice.market;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import com.algotrade.orderservice.broker.BrokerData;
import com.algotrade.orderservice.broker.BrokerDataException;
import com.algotrade.orderservice.broker.DayQuote;
import com.algotrade.orderservice.market.MarketDtos.IndexQuote;
import com.algotrade.orderservice.market.MarketDtos.Indices;
import com.algotrade.orderservice.market.MarketDtos.MarketQuote;
import com.algotrade.orderservice.market.MarketDtos.MarketQuotes;
import com.algotrade.orderservice.paper.PaperExchange;
import com.algotrade.orderservice.paper.PaperPriceBook.PaperPrice;
import com.algotrade.orderservice.paper.PaperPrices;
import com.algotrade.orderservice.trading.TradingException;

/**
 * Prices for the watchlist and the index strip, for one account, never mixed:
 * <ul>
 *   <li>A live broker (e.g. ZERODHA): that broker's prices with the user's own login (one call for
 *       all of them, kept 2 s), and nothing else. No login, or the broker does not know an
 *       instrument: no price. Never another broker's price, nor a paper one.</li>
 *   <li>PAPER: the paper price feed's live prices ({@link PaperPrices}), else the trader's typed
 *       ones, marked TYPED.</li>
 * </ul>
 * Never a made-up number.
 */
@Service
public class MarketService {

	/** More than any one watchlist (50) plus the index strip. */
	public static final int MAX_INSTRUMENTS = 60;

	private final Map<String, BrokerData> brokers;
	private final PaperPrices paper;

	public MarketService(List<BrokerData> brokerData, PaperPrices paper) {
		this.brokers = brokerData.stream().collect(Collectors.toUnmodifiableMap(BrokerData::code, Function.identity()));
		this.paper = paper;
	}

	/** @param brokerCode the account: PAPER or a live broker (checked against the side by the caller) */
	public MarketQuotes quotes(long userId, String brokerCode, List<String> raw) {
		Set<String> names = new LinkedHashSet<>();
		for (String r : raw == null ? List.<String>of() : raw) {
			for (String part : r.split(",")) {
				if (!part.isBlank()) {
					names.add(MarketNames.normalize(part));
				}
			}
		}
		if (names.isEmpty()) {
			return new MarketQuotes(List.of(), null, false, brokerCode);
		}
		if (names.size() > MAX_INSTRUMENTS) {
			throw TradingException.invalid("TOO_MANY_INSTRUMENTS",
					"At most " + MAX_INSTRUMENTS + " instruments at once; asked for " + names.size() + ".");
		}
		if (PaperExchange.CODE.equals(brokerCode)) {
			PaperPrices.Read read = paper.read(userId, names);
			List<MarketQuote> quotes = names.stream().map(name -> view(name, read.prices().get(name))).toList();
			return new MarketQuotes(quotes, read.note(), read.loginNeeded(), brokerCode);
		}
		BrokerData data = brokers.get(brokerCode);
		if (data == null) {
			throw TradingException.invalid("BROKER_NOT_AVAILABLE", brokerCode + " is not switched on here.");
		}
		Map<String, DayQuote> live = Map.of();
		String note = null;
		boolean loginNeeded = false;
		try {
			live = data.dayQuotes(userId, names);
		} catch (BrokerDataException e) {
			note = e.getMessage();
			loginNeeded = e.reason() == BrokerDataException.Reason.NOT_LOGGED_IN;
		}
		Map<String, DayQuote> found = live;
		List<MarketQuote> quotes = names.stream().map(name -> view(name, found.get(name), brokerCode)).toList();
		return new MarketQuotes(quotes, note, loginNeeded, brokerCode);
	}

	public Indices indices(long userId, String brokerCode) {
		MarketQuotes quotes = quotes(userId, brokerCode,
				MarketNames.STRIP.stream().map(MarketNames.Index::instrument).toList());
		List<IndexQuote> strip = MarketNames.STRIP.stream()
				.map(i -> new IndexQuote(i.instrument(), i.label(), quotes.quotes().stream()
						.filter(q -> q.instrument().equals(i.instrument())).findFirst().orElse(null)))
				.toList();
		return new Indices(strip, quotes.note(), quotes.loginNeeded(), brokerCode);
	}

	private static MarketQuote view(String instrument, DayQuote live, String source) {
		return live == null ? none(instrument)
				: view(instrument, live.lastPrice(), live.previousClose(), source, live.at());
	}

	private static MarketQuote view(String instrument, PaperPrice price) {
		return price == null ? none(instrument)
				: view(instrument, price.lastPrice(), price.previousClose(), price.source(), price.at());
	}

	private static MarketQuote view(String instrument, BigDecimal last, BigDecimal close, String source, Instant at) {
		BigDecimal change = close == null ? null : last.subtract(close);
		BigDecimal percent = change == null || close.signum() == 0 ? null
				: change.multiply(BigDecimal.valueOf(100)).divide(close, 2, RoundingMode.HALF_UP);
		return new MarketQuote(instrument, last, close, change, percent, source, at);
	}

	private static MarketQuote none(String instrument) {
		return new MarketQuote(instrument, null, null, null, null, null, null);
	}
}
