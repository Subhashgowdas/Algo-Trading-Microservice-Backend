package com.algotrade.marketdata.kite;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

import tools.jackson.databind.JsonNode;

import com.algotrade.marketdata.broker.BrokerAccess;
import com.algotrade.marketdata.broker.RequestBudget;
import com.algotrade.marketdata.broker.RequestBudget.Limits;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.port.QuoteSource;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Numbers;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.marketdata.ticks.Tick.Depth;

/** Kite's quote API: everything a FULL tick has. */
public class KiteQuotes implements QuoteSource {

	private static final DateTimeFormatter KITE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

	private final BrokerAccess access;
	private final KiteHttp http;
	private final RequestBudget budget;
	private final Limits limits;
	private final Clock clock;

	public KiteQuotes(BrokerAccess access, KiteHttp http, RequestBudget budget, Limits limits, Clock clock) {
		this.access = access;
		this.http = http;
		this.budget = budget;
		this.limits = limits;
		this.clock = clock;
	}

	@Override
	public int perRequest() {
		return KiteHttp.QUOTES_PER_CALL;
	}

	@Override
	public List<Tick> quotes(long userId, List<Instrument> instruments) {
		JsonNode data = access.with(userId, session -> {
			budget.acquire(session.apiKey(), limits);
			return http.quote(session, instruments.stream().map(Instrument::brokerSymbol).distinct().toList());
		});
		Instant now = clock.instant();
		List<Tick> ticks = new ArrayList<>(instruments.size());
		for (Instrument i : instruments) {
			JsonNode q = data.path(i.brokerSymbol());
			if (q.isObject()) {
				ticks.add(parse(i.token(), q, now));
			}
		}
		return ticks;
	}

	private Tick parse(long token, JsonNode q, Instant receivedAt) {
		JsonNode ohlc = q.path("ohlc");
		return new Tick(token, Numbers.decimal(q.path("last_price")), Numbers.whole(q.path("last_quantity")),
				Numbers.decimal(q.path("average_price")), Numbers.whole(q.path("volume")),
				Numbers.whole(q.path("buy_quantity")), Numbers.whole(q.path("sell_quantity")),
				Numbers.decimal(ohlc.path("open")), Numbers.decimal(ohlc.path("high")), Numbers.decimal(ohlc.path("low")),
				Numbers.decimal(ohlc.path("close")), time(q.path("last_trade_time")), Numbers.whole(q.path("oi")),
				Numbers.whole(q.path("oi_day_high")), Numbers.whole(q.path("oi_day_low")), time(q.path("timestamp")),
				depth(q.path("depth").path("buy")), depth(q.path("depth").path("sell")), Mode.FULL, Tick.REST, receivedAt);
	}

	private Instant time(JsonNode node) {
		String text = KiteHttp.text(node);
		if (text == null || text.isBlank()) {
			return null;
		}
		try {
			return LocalDateTime.parse(text.trim(), KITE_TIME).atZone(clock.getZone()).toInstant();
		} catch (RuntimeException e) {
			return null;
		}
	}

	private static List<Depth> depth(JsonNode levels) {
		if (!levels.isArray()) {
			return null;
		}
		List<Depth> out = new ArrayList<>();
		for (JsonNode l : levels) {
			var price = Numbers.decimal(l.path("price"));
			Long quantity = Numbers.whole(l.path("quantity"));
			Long orders = Numbers.whole(l.path("orders"));
			if (price != null) {
				out.add(new Depth(price, quantity == null ? 0 : quantity, orders == null ? 0 : orders.intValue()));
			}
		}
		return List.copyOf(out);
	}
}
