package com.algotrade.orderservice.market;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import com.algotrade.orderservice.broker.BrokerData;
import com.algotrade.orderservice.broker.BrokerDataException;
import com.algotrade.orderservice.broker.DayQuote;
import com.algotrade.orderservice.discipline.Quote;
import com.algotrade.orderservice.market.MarketDtos.IndexQuote;
import com.algotrade.orderservice.market.MarketDtos.Indices;
import com.algotrade.orderservice.market.MarketDtos.MarketQuote;
import com.algotrade.orderservice.market.MarketDtos.MarketQuotes;
import com.algotrade.orderservice.paper.PaperPriceBook;
import com.algotrade.orderservice.trading.TradingException;

/**
 * Prices for the watchlist and the index strip. From Zerodha when it is switched on and the user
 * has logged in today (one Kite call for all of them, kept 2 s); otherwise, or for what Kite does
 * not know, from the paper price book; otherwise none. Never a made-up number.
 */
@Service
public class MarketService {

	/** More than any one watchlist (50) plus the index strip. */
	public static final int MAX_INSTRUMENTS = 60;
	static final String ZERODHA = "ZERODHA";

	private final Optional<BrokerData> zerodha;
	private final PaperPriceBook paper;

	public MarketService(List<BrokerData> brokerData, PaperPriceBook paper) {
		this.zerodha = brokerData.stream().filter(d -> ZERODHA.equals(d.code())).findFirst();
		this.paper = paper;
	}

	public MarketQuotes quotes(long userId, List<String> raw) {
		Set<String> names = new LinkedHashSet<>();
		for (String r : raw == null ? List.<String>of() : raw) {
			for (String part : r.split(",")) {
				if (!part.isBlank()) {
					names.add(MarketNames.normalize(part));
				}
			}
		}
		if (names.isEmpty()) {
			return new MarketQuotes(List.of(), null, false);
		}
		if (names.size() > MAX_INSTRUMENTS) {
			throw TradingException.invalid("TOO_MANY_INSTRUMENTS",
					"At most " + MAX_INSTRUMENTS + " instruments at once; asked for " + names.size() + ".");
		}
		Map<String, DayQuote> live = Map.of();
		String note = null;
		boolean loginNeeded = false;
		if (zerodha.isPresent()) {
			try {
				live = zerodha.get().dayQuotes(userId, names);
			} catch (BrokerDataException e) {
				note = e.getMessage();
				loginNeeded = e.reason() == BrokerDataException.Reason.NOT_LOGGED_IN;
			}
		}
		Map<String, DayQuote> found = live;
		List<MarketQuote> quotes = names.stream().map(name -> view(name, found.get(name))).collect(Collectors.toList());
		return new MarketQuotes(quotes, note, loginNeeded);
	}

	public Indices indices(long userId) {
		MarketQuotes quotes = quotes(userId, MarketNames.STRIP.stream().map(MarketNames.Index::instrument).toList());
		List<IndexQuote> strip = MarketNames.STRIP.stream()
				.map(i -> new IndexQuote(i.instrument(), i.label(), quotes.quotes().stream()
						.filter(q -> q.instrument().equals(i.instrument())).findFirst().orElse(null)))
				.toList();
		return new Indices(strip, quotes.note(), quotes.loginNeeded());
	}

	private MarketQuote view(String instrument, DayQuote live) {
		if (live != null) {
			BigDecimal close = live.previousClose();
			BigDecimal change = close == null ? null : live.lastPrice().subtract(close);
			BigDecimal percent = change == null || close.signum() == 0 ? null
					: change.multiply(BigDecimal.valueOf(100)).divide(close, 2, RoundingMode.HALF_UP);
			return new MarketQuote(instrument, live.lastPrice(), close, change, percent, ZERODHA, live.at());
		}
		Optional<Quote> book = paper.quote(instrument);
		if (book.isPresent()) {
			return new MarketQuote(instrument, book.get().lastPrice(), null, null, null, "PAPER", book.get().at());
		}
		return new MarketQuote(instrument, null, null, null, null, null, null);
	}
}
