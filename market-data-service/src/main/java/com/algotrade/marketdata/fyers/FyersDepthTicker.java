package com.algotrade.marketdata.fyers;

import java.net.URI;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import com.algotrade.marketdata.config.MarketDataProperties.Fyers;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.port.InstrumentCatalog;
import com.algotrade.marketdata.port.TickerChannel;
import com.algotrade.marketdata.port.TickerProtocol;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.security.brokersession.BrokerSession;

import tools.jackson.databind.json.JsonMapper;

/**
 * Fyers's tick-by-tick socket: the order book 50 levels deep, for NSE shares and NSE futures and options. We subscribe
 * with JSON on one channel; the books come as Protocol Buffers ({@link FyersOrderBook}). The plan says how many
 * instruments it takes: one on Standard.
 */
class FyersDepthTicker implements TickerProtocol {

	private static final String CHANNEL = "1";
	private static final int SUBSCRIBE = 1;
	private static final int UNSUBSCRIBE = -1;

	private final Fyers settings;
	private final InstrumentCatalog catalog;
	private final Function<BrokerSession, Fyers.Plan> plans;
	private final JsonMapper json = JsonMapper.builder().build();

	FyersDepthTicker(Fyers settings, InstrumentCatalog catalog, Function<BrokerSession, Fyers.Plan> plans) {
		this.settings = settings;
		this.catalog = catalog;
		this.plans = plans;
	}

	/** NSE shares and NSE derivatives; not an index, and no other exchange. */
	static boolean gives(Instrument instrument) {
		return ("NSE".equals(instrument.exchange()) && !instrument.isIndex()) || "NFO".equals(instrument.exchange());
	}

	@Override
	public TickerChannel open(BrokerSession session) {
		return new Channel(session.authorization("{apiKey}:{accessToken}"), plans.apply(session).deepBooks());
	}

	private final class Channel implements TickerChannel {

		private final String authorization;
		private final int capacity;
		private final Map<Long, FyersOrderBook> books = new ConcurrentHashMap<>();
		private volatile Instant beatAt = Instant.EPOCH;

		Channel(String authorization, int capacity) {
			this.authorization = authorization;
			this.capacity = capacity;
		}

		@Override
		public URI uri() {
			return settings.depthUrl();
		}

		@Override
		public Map<String, String> headers() {
			return Map.of("Authorization", authorization);
		}

		@Override
		public int capacity() {
			return capacity;
		}

		@Override
		public Duration silentFor() {
			return settings.silentFor();
		}

		@Override
		public List<Frame> heartbeat(Instant now) {
			if (now.isBefore(beatAt.plus(settings.heartbeatEvery()))) {
				return List.of();
			}
			beatAt = now;
			return List.of(new Frame.Text("ping"));
		}

		@Override
		public List<Frame> change(Map<Long, Mode> before, Map<Long, Mode> after) {
			List<Long> gone = before.keySet().stream().filter(t -> !after.containsKey(t)).toList();
			List<Long> fresh = after.keySet().stream().filter(t -> !before.containsKey(t)).toList();
			gone.forEach(books::remove);
			fresh.forEach(token -> books.put(token, new FyersOrderBook()));
			List<Frame> frames = new ArrayList<>();
			subscribe(UNSUBSCRIBE, gone, frames);
			subscribe(SUBSCRIBE, fresh, frames);
			if (before.isEmpty() && !frames.isEmpty()) {
				frames.add(text(2, Map.of("resumeChannels", List.of(CHANNEL), "pauseChannels", List.of())));
			}
			return frames;
		}

		private void subscribe(int what, Collection<Long> tokens, List<Frame> frames) {
			List<String> symbols = tokens.stream().flatMap(t -> catalog.byToken(t).stream()).map(Instrument::brokerSymbol).toList();
			if (!symbols.isEmpty()) {
				frames.add(text(1, Map.of("subs", what, "symbols", symbols, "mode", "depth", "channel", CHANNEL)));
			}
		}

		private Frame text(int type, Map<String, Object> data) {
			return new Frame.Text(json.writeValueAsString(Map.of("type", type, "data", data)));
		}

		/** SocketMessage: feeds = 2 (a map: key = 1, value = 2), snapshot = 3, msg = 4, error = 5. */
		@Override
		public Message read(ByteBuffer binary, Instant receivedAt) {
			ProtoFields in = new ProtoFields(binary);
			List<ProtoFields> feeds = new ArrayList<>();
			boolean snapshot = false;
			boolean error = false;
			String says = "";
			while (in.next()) {
				switch (in.field()) {
					case 2 -> feeds.add(in.message());
					case 3 -> snapshot = in.number() != 0;
					case 4 -> says = in.text();
					case 5 -> error = in.number() != 0;
					default -> { }
				}
			}
			if (error) {
				return Message.notice("order book: " + says);
			}
			Map<Long, Tick> ticks = new HashMap<>();
			for (ProtoFields entry : feeds) {
				while (entry.next()) {
					if (entry.field() == 2) {
						Tick tick = feed(entry.message(), snapshot, receivedAt);
						if (tick != null) {
							ticks.put(tick.token(), tick);
						}
					}
				}
			}
			return Message.ticks(List.copyOf(ticks.values()));
		}

		/** MarketFeed: depth = 5, token = 8, snapshot = 10. Its fields may come in any order: the depth is read last. */
		private Tick feed(ProtoFields feed, boolean snapshot, Instant receivedAt) {
			ProtoFields depth = null;
			long token = 0;
			boolean whole = snapshot;
			while (feed.next()) {
				switch (feed.field()) {
					case 5 -> depth = feed.message();
					case 8 -> token = Long.parseLong(feed.text());
					case 10 -> whole |= feed.number() != 0;
					default -> { }
				}
			}
			FyersOrderBook book = books.get(token);
			if (depth == null || book == null) {
				return null;
			}
			book.read(depth, whole);
			return Tick.depth(token, book.bids(), book.asks(), receivedAt);
		}

		/** "pong", and answers to what we sent. */
		@Override
		public Message read(String text) {
			return Message.NOTHING;
		}
	}
}
