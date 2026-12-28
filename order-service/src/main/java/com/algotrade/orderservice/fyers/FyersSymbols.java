package com.algotrade.orderservice.fyers;

import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;

import com.algotrade.orderservice.broker.InstrumentName;
import com.algotrade.orderservice.broker.http.BrokerJson;
import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.cache.TtlCache;
import com.algotrade.orderservice.instruments.Exchange;
import com.algotrade.orderservice.instruments.InstrumentCatalog;

/**
 * AlgoTrade's instrument names and Fyers's, both ways. AlgoTrade names an instrument the same at every
 * broker; Fyers names the exchange group and, for shares, the series:
 * <table>
 * <tr><th>AlgoTrade</th><th>Fyers</th></tr>
 * <tr><td>NSE:SBIN, NSE:XYZ-BE</td><td>NSE:SBIN-EQ, NSE:XYZ-BE</td></tr>
 * <tr><td>BSE:SBIN</td><td>BSE:SBIN-A (the group is on Fyers's list only)</td></tr>
 * <tr><td>NFO:, BFO:, CDS:, MCX: contracts</td><td>NSE:, BSE:, NSE:, MCX: and the same symbol</td></tr>
 * </table>
 */
final class FyersSymbols {

	/** A share's name on the list changes with its series, a few times a year. */
	private static final Duration KEPT = Duration.ofHours(1);
	private static final int MOST = 20_000;
	/** NSE series other than EQ are part of AlgoTrade's name; a dash alone is not one (BAJAJ-AUTO). */
	private static final Pattern NSE_SERIES = Pattern.compile(".+-[A-Z][A-Z0-9]");
	private static final int CASH = 10;
	private static final int DERIVATIVES = 11;
	private static final int CURRENCY = 12;
	private static final Pattern CONTRACT = Pattern.compile(".*[0-9].*(FUT|CE|PE)");

	private final InstrumentCatalog catalog;
	private final TtlCache<String, Optional<String>> listed;

	FyersSymbols(InstrumentCatalog catalog, Clock clock) {
		this.catalog = catalog;
		this.listed = new TtlCache<>(KEPT, MOST, Optional::isPresent, clock);
	}

	/** @throws IllegalArgumentException when Fyers does not trade it, or its name there cannot be known now */
	String toFyers(String instrument) {
		InstrumentName name = InstrumentName.parse(instrument, "Fyers");
		return switch (name.exchange()) {
			case NFO, CDS -> "NSE:" + name.symbol();
			case BFO -> "BSE:" + name.symbol();
			case MCX -> "MCX:" + name.symbol();
			case BCD -> throw new IllegalArgumentException("Fyers does not trade " + instrument + ".");
			case NSE, BSE -> listed.get(instrument, this::onTheList).or(() -> byRule(name))
					.orElseThrow(() -> new IllegalArgumentException("Fyers's name for " + instrument
							+ " is not known: its instrument list does not have it, or cannot be read now."));
		};
	}

	private Optional<String> onTheList(String instrument) {
		try {
			return Optional.ofNullable(catalog.find(null, FyersBroker.CODE, instrument).item())
					.map(item -> item.brokerSymbol()).filter(symbol -> !symbol.isBlank());
		} catch (BrokerDataException e) {
			return Optional.empty();
		}
	}

	/** Without the list an NSE share can still be sold: its name follows from its series. A BSE one cannot. */
	private static Optional<String> byRule(InstrumentName name) {
		if (name.exchange() != Exchange.NSE) {
			return Optional.empty();
		}
		return Optional.of(name + (NSE_SERIES.matcher(name.symbol()).matches() ? "" : "-EQ"));
	}

	/** The instrument of an order, position or holding; empty for what AlgoTrade does not trade (mutual funds). */
	static Optional<String> fromFyers(JsonNode node) {
		String symbol = BrokerJson.text(node.path(Fyers.SYMBOL));
		int colon = symbol == null ? -1 : symbol.indexOf(':');
		if (colon <= 0) {
			return Optional.empty();
		}
		String name = symbol.substring(colon + 1);
		int segment = node.path(Fyers.SEGMENT).asInt(CONTRACT.matcher(name).matches() ? DERIVATIVES : CASH);
		int dash = name.lastIndexOf('-');
		return switch (symbol.substring(0, colon)) {
			case "NSE" -> switch (segment) {
				case CASH -> Optional.of("NSE:" + (name.endsWith("-EQ") ? name.substring(0, dash) : name));
				case DERIVATIVES -> Optional.of("NFO:" + name);
				case CURRENCY -> Optional.of("CDS:" + name);
				default -> Optional.empty();
			};
			case "BSE" -> switch (segment) {
				case CASH -> Optional.of("BSE:" + (dash > 0 ? name.substring(0, dash) : name));
				case DERIVATIVES -> Optional.of("BFO:" + name);
				default -> Optional.empty();
			};
			case "MCX" -> Optional.of("MCX:" + name);
			default -> Optional.empty();
		};
	}
}
