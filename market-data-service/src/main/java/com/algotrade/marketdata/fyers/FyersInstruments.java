package com.algotrade.marketdata.fyers;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.algotrade.marketdata.config.MarketDataProperties.Fyers;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.port.InstrumentSource;
import com.algotrade.marketdata.ticks.Numbers;

/**
 * Fyers's symbol lists: public files, one per market, new each morning. Each is one JSON object of a row per symbol,
 * up to 100 MB unzipped, so it is read row by row.
 * <p>
 * Each instrument gets the name every broker's instruments have here (NSE:SBIN, NFO:NIFTY26DECFUT, NSE:NIFTY 50) and
 * keeps Fyers's own (NSE:SBIN-EQ) for asking Fyers. A row that cannot be read is left out and counted.
 */
class FyersInstruments implements InstrumentSource {

	/** Fyers's code of an index among its instrument types. */
	private static final int INDEX = 10;
	private static final String INDEX_SUFFIX = "-INDEX";
	private static final String ORDINARY_SERIES = "EQ";
	private static final Pattern SYMBOL = Pattern.compile("[A-Z0-9&_.\\- ]{1,60}");
	/** Each list and the exchange its instruments are on here. */
	private static final Map<String, String> EXCHANGES = Map.of("NSE_CM", "NSE", "BSE_CM", "BSE", "NSE_FO", "NFO", "BSE_FO", "BFO",
			"MCX_COM", "MCX", "NSE_CD", "CDS");

	/**
	 * What the lists say beside the instruments.
	 *
	 * @param indexNames each index's name on the price socket, by token
	 * @param previousOi open interest at the last close, by instrument
	 * @param expiries   the moment of each expiry as Fyers writes it, by {@link #chain}
	 */
	private record Extras(Map<Long, String> indexNames, Map<String, Long> previousOi, Map<String, Long> expiries) {}

	private final FyersHttp http;
	private final Fyers settings;
	private final ZoneId zone;
	private final JsonMapper json = JsonMapper.builder().build();
	private volatile Extras extras = new Extras(Map.of(), Map.of(), Map.of());

	FyersInstruments(FyersHttp http, Fyers settings, ZoneId zone) {
		this.http = http;
		this.settings = settings;
		this.zone = zone;
		settings.lists().stream().filter(l -> !EXCHANGES.containsKey(l)).findFirst().ifPresent(l -> {
			throw new IllegalArgumentException("app.fyers.lists names " + l + "; it is one of " + EXCHANGES.keySet());
		});
	}

	@Override
	public boolean needsLogin() {
		return false;
	}

	@Override
	public Rows load(long userId) {
		Map<String, String> names = new HashMap<>();
		http.file(settings.indexNames(), body -> json.readTree(body).properties().forEach(e -> names.put(e.getKey(), e.getValue().asString(""))));
		Reading reading = new Reading(names);
		for (String list : settings.lists()) {
			http.file(list + "_sym_master.json", body -> reading.read(EXCHANGES.get(list), body));
		}
		extras = new Extras(Map.copyOf(reading.indexNames), Map.copyOf(reading.previousOi), Map.copyOf(reading.expiries));
		return new Rows(reading.rows, reading.skipped);
	}

	/** An index's name on the price socket (Nifty 50); null when the token is no index's. */
	String indexName(long token) {
		return extras.indexNames().get(token);
	}

	/** Open interest at the last close, by instrument. */
	Map<String, Long> previousOi(Collection<String> instruments) {
		Map<String, Long> all = extras.previousOi();
		Map<String, Long> out = new HashMap<>();
		instruments.forEach(i -> {
			Long oi = all.get(i);
			if (oi != null) {
				out.put(i, oi);
			}
		});
		return out;
	}

	/** The expiry as Fyers's option chain wants it (epoch seconds), or null. */
	Long expiryOf(String exchange, String underlying, LocalDate expiry) {
		return extras.expiries().get(chain(exchange, underlying, expiry));
	}

	private static String chain(String exchange, String underlying, LocalDate expiry) {
		return exchange + "|" + underlying + "|" + expiry;
	}

	/** One reading of all the lists. */
	private final class Reading {

		private final Map<String, String> socketNames;
		private final List<Instrument> rows = new ArrayList<>(130_000);
		private final Map<Long, String> indexNames = new HashMap<>();
		private final Map<String, Long> previousOi = new HashMap<>();
		private final Map<String, Long> expiries = new HashMap<>();
		private int skipped;

		Reading(Map<String, String> socketNames) {
			this.socketNames = socketNames;
		}

		/** @throws IllegalArgumentException when the file is not a symbol list */
		void read(String exchange, InputStream body) throws IOException {
			try (JsonParser in = json.createParser(body)) {
				if (in.nextToken() != JsonToken.START_OBJECT) {
					throw new IllegalArgumentException("not a symbol list");
				}
				while (in.nextToken() == JsonToken.PROPERTY_NAME) {
					String symbol = in.currentName();
					in.nextToken();
					JsonNode row = in.readValueAsTree();
					Instrument read = instrument(exchange, symbol, row);
					if (read == null) {
						skipped++;
					} else {
						rows.add(read);
					}
				}
			}
		}

		private Instrument instrument(String exchange, String symbol, JsonNode row) {
			try {
				long token = Long.parseLong(row.path("fyToken").asString(""));
				boolean cash = "NSE".equals(exchange) || "BSE".equals(exchange);
				if (row.path("exInstType").asInt(-1) == INDEX) {
					return index(exchange, symbol, row, token);
				}
				String name = cash ? share(exchange, row) : symbol.substring(symbol.indexOf(':') + 1).toUpperCase(Locale.ROOT);
				BigDecimal tick = Numbers.decimal(row.path("tickSize"));
				int lot = row.path("minLotSize").asInt(0);
				if (token <= 0 || !SYMBOL.matcher(name).matches() || tick == null || tick.signum() <= 0 || lot <= 0) {
					return null;
				}
				if (cash) {
					return new Instrument(token, exchange, name, row.path("exSymName").asString(name).toUpperCase(Locale.ROOT),
							Instrument.SHARE, exchange, null, null, tick, lot, symbol);
				}
				return contract(exchange, symbol, row, token, name, tick, lot);
			} catch (RuntimeException e) {
				return null;
			}
		}

		/** NSE's ordinary shares go by their symbol, its other series by symbol and series (SGBFEB32-GB); BSE has no series. */
		private static String share(String exchange, JsonNode row) {
			String symbol = row.path("exSymbol").asString("").toUpperCase(Locale.ROOT);
			String series = row.path("exSeries").asString("");
			return "BSE".equals(exchange) || ORDINARY_SERIES.equals(series) ? symbol : symbol + "-" + series.toUpperCase(Locale.ROOT);
		}

		private Instrument index(String exchange, String symbol, JsonNode row, long token) {
			String onSocket = socketNames.getOrDefault(symbol, "");
			String own = settings.indexAliases().get(symbol);
			String name = (own != null ? own : !onSocket.isBlank() ? onSocket : row.path("exSymbol").asString("")).toUpperCase(Locale.ROOT);
			if (token <= 0 || !SYMBOL.matcher(name).matches()) {
				return null;
			}
			String bare = symbol.substring(symbol.indexOf(':') + 1);
			indexNames.put(token, !onSocket.isBlank() ? onSocket
					: bare.endsWith(INDEX_SUFFIX) ? bare.substring(0, bare.length() - INDEX_SUFFIX.length()) : bare);
			return new Instrument(token, exchange, name, name, Instrument.SHARE, Instrument.INDEX_SEGMENT, null, null, BigDecimal.ZERO, 0,
					symbol);
		}

		private static BigDecimal contractSize(JsonNode row) {
			BigDecimal size = Numbers.decimal(row.path("qtyMultiplier"));
			return size == null || size.signum() <= 0 ? null : size;
		}

		private Instrument contract(String exchange, String symbol, JsonNode row, long token, String name, BigDecimal tick, int lot) {
			long expiresAt = row.path("expiryDate").asLong(0);
			String side = row.path("optType").asString("");
			boolean option = Instrument.CALL.equals(side) || Instrument.PUT.equals(side);
			BigDecimal strike = option ? Numbers.decimal(row.path("strikePrice")) : null;
			String underlying = row.path("underSym").asString("").toUpperCase(Locale.ROOT);
			if (expiresAt <= 0 || underlying.isEmpty() || option && (strike == null || strike.signum() <= 0)) {
				return null;
			}
			LocalDate expiry = LocalDate.ofInstant(Instant.ofEpochSecond(expiresAt), zone);
			Instrument contract = new Instrument(token, exchange, name, underlying, option ? side : Instrument.FUTURE,
					exchange + (option ? "-OPT" : "-FUT"), expiry, strike, tick, lot, symbol, contractSize(row), null);
			if (option) {
				expiries.putIfAbsent(chain(exchange, underlying, expiry), expiresAt);
			}
			long oi = row.path("previousOi").asLong(0);
			if (oi > 0) {
				previousOi.put(contract.instrument(), oi);
			}
			return contract;
		}
	}
}
