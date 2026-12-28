package com.algotrade.marketdata.options;

import java.util.Arrays;
import java.util.List;

import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.instruments.Exchange;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.port.InstrumentCatalog;

/** What there are options on, and what each of them is priced on. */
public class Underlyings {

	/** What an underlying is to a trader. */
	public enum Kind {
		INDEX, STOCK, COMMODITY, CURRENCY
	}

	/**
	 * @param exchange where its options are listed (NFO, BFO, MCX, CDS, BCD)
	 * @param spot     the instrument it is opened by (NSE:NIFTY 50, NSE:INFY, MCX:CRUDEOIL), and what its options are
	 *                 priced on, but for a commodity, whose nearest future is taken with each expiry; null for a
	 *                 currency, for the same reason
	 */
	public record Underlying(String exchange, String name, Kind kind, String spot) {}

	private final InstrumentCatalog index;
	private final MarketDataProperties.Options settings;

	public Underlyings(InstrumentCatalog index, MarketDataProperties.Options settings) {
		this.index = index;
		this.settings = settings;
	}

	/** Those of {@code exchange}, or of every exchange that lists options when it is left out; indices first, then A to Z. */
	public List<Underlying> list(long userId, String exchange) {
		List<Exchange> exchanges = exchange == null || exchange.isBlank()
				? Arrays.stream(Exchange.values()).filter(Exchange::hasOptions).toList()
				: List.of(Exchange.valueOf(OptionChainService.exchange(exchange)));
		return exchanges.stream()
				.flatMap(e -> index.underlyings(userId, e.name()).stream().map(name -> underlying(e, name))
						.sorted((a, b) -> a.kind().compareTo(b.kind())))
				.toList();
	}

	private Underlying underlying(Exchange exchange, String name) {
		String mapped = settings.spots().get(name);
		if (mapped != null) {
			return new Underlying(exchange.name(), name, Kind.INDEX, mapped);
		}
		return exchange.cash().map(cash -> new Underlying(exchange.name(), name, Kind.STOCK, cash.name() + ":" + name))
				.orElseGet(() -> exchange == Exchange.MCX ? new Underlying(exchange.name(), name, Kind.COMMODITY,
						index.listed(exchange.name() + ":" + name).map(Instrument::instrument).orElse(null))
						: new Underlying(exchange.name(), name, Kind.CURRENCY, null));
	}
}
