package com.algotrade.marketdata.ticker;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.kite.KiteAccess;
import com.algotrade.marketdata.kite.KiteHttp;
import com.algotrade.marketdata.kite.RateGate;
import com.algotrade.marketdata.port.QuoteSnapshot;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Numbers;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.marketdata.ticks.Tick.Depth;
import com.algotrade.marketdata.ticks.TickBook;
import com.algotrade.security.brokersession.BrokerSession;

import tools.jackson.databind.JsonNode;

/**
 * The latest state of instruments for one user: from the stream when it is live for them, else
 * from Kite's quote API (500 a call, at its 1-a-second limit), which also fills the book. Every
 * read subscribes what it read for a while, so the next one comes from the stream.
 */
public class Quotes implements QuoteSnapshot {

	private static final DateTimeFormatter KITE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
	private static final int PER_CALL = 500;

	private final KiteAccess kite;
	private final KiteHttp http;
	private final TickBook book;
	private final KiteTicker ticker;
	private final Subscriptions subscriptions;
	private final RateGate gate;
	private final Clock clock;

	public Quotes(KiteAccess kite, KiteHttp http, TickBook book, KiteTicker ticker, Subscriptions subscriptions,
			RateGate gate, Clock clock) {
		this.kite = kite;
		this.http = http;
		this.book = book;
		this.ticker = ticker;
		this.subscriptions = subscriptions;
		this.gate = gate;
		this.clock = clock;
	}

	/**
	 * Ticks by token; an instrument Kite gives nothing for is left out.
	 *
	 * @throws com.algotrade.marketdata.kite.MarketDataException OFF, NOT_LOGGED_IN, UNAVAILABLE, RATE_LIMITED
	 */
	@Override
	public Map<Long, Tick> read(long userId, Collection<Instrument> instruments, Mode mode) {
		BrokerSession session = kite.session(userId);
		Map<Long, Mode> wanted = new LinkedHashMap<>();
		instruments.forEach(i -> wanted.put(i.token(), mode));
		subscriptions.touch(userId, wanted);
		Map<Long, Tick> out = new LinkedHashMap<>();
		List<Instrument> missing = new ArrayList<>();
		for (Instrument i : instruments) {
			var entry = book.get(i.token());
			if (ticker.isLive(i.token()) && entry.isPresent() && entry.get().tick().mode().ordinal() >= mode.ordinal()) {
				out.put(i.token(), entry.get().tick());
			} else {
				missing.add(i);
			}
		}
		for (int from = 0; from < missing.size(); from += PER_CALL) {
			List<Instrument> chunk = missing.subList(from, Math.min(missing.size(), from + PER_CALL));
			JsonNode data = kite.with(userId, s -> {
				gate.acquire(session.apiKey());
				return http.quote(s, chunk.stream().map(Instrument::instrument).toList());
			});
			Instant now = clock.instant();
			for (Instrument i : chunk) {
				JsonNode q = data.path(i.instrument());
				if (q.isObject()) {
					book.put(parse(i.token(), q, now));
					book.get(i.token()).ifPresent(e -> out.put(i.token(), e.tick()));
				}
			}
		}
		return out;
	}

	/** One instrument of Kite's quote answer, as a tick (source REST, mode FULL). */
	Tick parse(long token, JsonNode q, Instant receivedAt) {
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
