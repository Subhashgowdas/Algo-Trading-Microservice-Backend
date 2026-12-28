package com.algotrade.marketdata.fyers;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import tools.jackson.databind.JsonNode;

import com.algotrade.marketdata.broker.BrokerAccess;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.port.QuoteSource;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Numbers;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.marketdata.ticks.Tick.Depth;

/**
 * Fyers's quotes: {@code GET /data/quotes}, 50 symbols a request. They have the day's prices, the volume and the
 * price of the best bid and ask, but not how many are bid for, and no open interest.
 */
class FyersQuotes implements QuoteSource {

	private static final int PER_REQUEST = 50;
	private static final long DAY = Duration.ofDays(1).toSeconds();

	private final BrokerAccess access;
	private final FyersHttp http;
	private final Clock clock;

	FyersQuotes(BrokerAccess access, FyersHttp http, Clock clock) {
		this.access = access;
		this.http = http;
		this.clock = clock;
	}

	@Override
	public int perRequest() {
		return PER_REQUEST;
	}

	@Override
	public List<Tick> quotes(long userId, List<Instrument> instruments) {
		if (instruments.isEmpty()) {
			return List.of();
		}
		Map<String, Long> tokens = new LinkedHashMap<>();
		instruments.forEach(i -> tokens.put(i.brokerSymbol(), i.token()));
		String symbols = tokens.keySet().stream().collect(Collectors.joining(","));
		JsonNode rows = access.with(userId, session -> http.data(session, "quotes", Map.of("symbols", symbols))).path("d");
		Instant now = clock.instant();
		List<Tick> ticks = new ArrayList<>(instruments.size());
		for (JsonNode row : rows) {
			Long token = tokens.get(row.path("n").asString(""));
			JsonNode v = row.path("v");
			if (token != null && "ok".equals(row.path("s").asString("ok")) && v.path("lp").isNumber()) {
				ticks.add(tick(token, v, now));
			}
		}
		return ticks;
	}

	private Tick tick(long token, JsonNode v, Instant now) {
		return new Tick(token, Numbers.decimal(v.path("lp")), null, Numbers.decimal(v.path("atp")), Numbers.whole(v.path("volume")),
				null, null, Numbers.decimal(v.path("open_price")), Numbers.decimal(v.path("high_price")),
				Numbers.decimal(v.path("low_price")), previousClose(v), null, null, null, null,
				time(v.path("tt").asLong(0), now), best(v.path("bid")), best(v.path("ask")), Mode.QUOTE, Tick.REST, now);
	}

	/**
	 * The close the day's change is counted from. After the market closes Fyers puts the day's own close in
	 * {@code prev_close_price}, which would make every change 0; its {@code ch} stays the day's change.
	 */
	private static BigDecimal previousClose(JsonNode v) {
		return v.path("ch").isNumber() ? Numbers.plain(Numbers.decimal(v.path("lp")).subtract(Numbers.decimal(v.path("ch"))))
				: Numbers.decimal(v.path("prev_close_price"));
	}

	/** Fyers gives the day, not the time: today's price is of now (null), another day's is of that day. */
	private Instant time(long seconds, Instant now) {
		if (seconds <= 0) {
			return null;
		}
		Instant at = Instant.ofEpochSecond(seconds);
		boolean today = LocalDate.ofInstant(at, clock.getZone()).equals(LocalDate.ofInstant(now, clock.getZone()));
		return today && seconds % DAY == 0 ? null : at;
	}

	private static List<Depth> best(JsonNode price) {
		BigDecimal value = Numbers.decimal(price);
		return value == null || value.signum() <= 0 ? null : List.of(new Depth(value, 0, 0));
	}
}
