package com.algotrade.orderservice.market;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.stereotype.Service;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.BrokerRegistry;
import com.algotrade.orderservice.broker.model.DayQuote;
import com.algotrade.orderservice.broker.model.PriceRead;
import com.algotrade.orderservice.market.MarketDtos.IndexQuote;
import com.algotrade.orderservice.market.MarketDtos.Indices;
import com.algotrade.orderservice.market.MarketDtos.MarketQuote;
import com.algotrade.orderservice.market.MarketDtos.MarketQuotes;
import com.algotrade.orderservice.paper.PaperPrices;
import com.algotrade.orderservice.trading.TradingError;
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

	private final BrokerRegistry brokers;
	private final MarketProperties settings;

	public MarketService(BrokerRegistry brokers, MarketProperties settings) {
		this.brokers = brokers;
		this.settings = settings;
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
		if (names.size() > settings.maxInstruments()) {
			throw new TradingException(TradingError.TOO_MANY_INSTRUMENTS,
					"At most " + settings.maxInstruments() + " instruments at once; asked for " + names.size() + ".");
		}
		Broker broker = brokers.find(brokerCode).orElseThrow(
				() -> new TradingException(TradingError.BROKER_NOT_AVAILABLE, brokerCode + " is not switched on here."));
		PriceRead read = broker.prices().read(userId, names);
		List<MarketQuote> quotes = names.stream().map(name -> view(name, read.quotes().get(name), brokerCode)).toList();
		return new MarketQuotes(quotes, read.note(), read.loginNeeded(), brokerCode);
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

	/** @param brokerCode the source shown when the quote names none of its own */
	private static MarketQuote view(String instrument, DayQuote quote, String brokerCode) {
		return quote == null ? none(instrument) : view(instrument, quote.lastPrice(), quote.previousClose(),
				quote.source() == null ? brokerCode : quote.source(), quote.at());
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
