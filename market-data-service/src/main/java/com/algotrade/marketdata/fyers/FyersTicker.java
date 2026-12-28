package com.algotrade.marketdata.fyers;

import java.net.URI;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.LongFunction;

import com.algotrade.marketdata.config.MarketDataProperties.Fyers;
import com.algotrade.marketdata.fyers.FyersWire.Record;
import com.algotrade.marketdata.port.TickerChannel;
import com.algotrade.marketdata.port.TickerProtocol;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.marketdata.ticks.Tick.Depth;
import com.algotrade.security.brokersession.BrokerSession;

/**
 * Fyers's price socket. We log in with a message, subscribe once Fyers has taken it, and acknowledge the prices
 * every so many messages. An instrument's prices carry its best bid and ask; five levels of depth are a second topic,
 * subscribed for {@link Mode#FULL}. How many instruments it streams depends on the user's plan.
 */
class FyersTicker implements TickerProtocol {

	/** Topics per subscribe message. */
	private static final int CHUNK = 500;
	/** The exchange of an instrument, by the first four digits of its token. */
	private static final Map<String, String> SEGMENTS = Map.of("1010", "nse_cm", "1011", "nse_fo", "1012", "cde_fo", "1020", "nse_com",
			"1120", "mcx_fo", "1210", "bse_cm", "1211", "bse_fo", "1212", "bcs_fo");
	/** A token is its exchange (4 digits), a date (6) and the exchange's own number. */
	private static final int SEGMENT_DIGITS = 4;
	private static final int NUMBER_FROM = 10;

	private final Fyers settings;
	private final LongFunction<String> indexNames;
	private final Function<BrokerSession, Fyers.Plan> plans;

	/** @param indexNames an index's name on the socket by its token, null for anything else */
	FyersTicker(Fyers settings, LongFunction<String> indexNames, Function<BrokerSession, Fyers.Plan> plans) {
		this.settings = settings;
		this.indexNames = indexNames;
		this.plans = plans;
	}

	@Override
	public TickerChannel open(BrokerSession session) {
		return new Channel(session.authorization("{apiKey}:{accessToken}"), plans.apply(session).streamed());
	}

	/** What to subscribe for one instrument; empty for a token that is not Fyers's. */
	private List<String> topics(long token, Mode mode) {
		String digits = Long.toString(token);
		String segment = digits.length() <= NUMBER_FROM ? null : SEGMENTS.get(digits.substring(0, SEGMENT_DIGITS));
		if (segment == null) {
			return List.of();
		}
		String index = indexNames.apply(token);
		if (index != null) {
			return List.of(FyersTopic.INDEX + "|" + segment + "|" + index);
		}
		String of = "|" + segment + "|" + digits.substring(NUMBER_FROM);
		return mode == Mode.FULL ? List.of(FyersTopic.PRICES + of, FyersTopic.DEPTH + of) : List.of(FyersTopic.PRICES + of);
	}

	private final class Channel implements TickerChannel {

		private final String token;
		private final int capacity;
		/** The instrument of each topic subscribed now. */
		private final Map<String, Long> subscribed = new ConcurrentHashMap<>();
		/** By the number Fyers gives a topic on this socket; used by the socket's reader alone. */
		private final Map<Integer, FyersTopic> topics = new HashMap<>();
		private final Map<Long, List<List<Depth>>> depths = new ConcurrentHashMap<>();
		private volatile boolean ready;
		private volatile Instant beatAt = Instant.EPOCH;
		private long acknowledgeEvery;
		private long unacknowledged;

		Channel(String token, int capacity) {
			this.token = token;
			this.capacity = capacity;
		}

		@Override
		public URI uri() {
			return settings.wsUrl();
		}

		@Override
		public List<Frame> opening() {
			return List.of(new Frame.Binary(FyersWire.login(token, settings.source())), new Frame.Binary(FyersWire.fullPrices()));
		}

		@Override
		public boolean ready() {
			return ready;
		}

		@Override
		public int capacity() {
			return capacity;
		}

		/** Depth is a topic of its own. */
		@Override
		public int cost(Mode mode) {
			return mode == Mode.FULL ? 2 : 1;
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
			return List.of(new Frame.Binary(FyersWire.heartbeat()), new Frame.Ping());
		}

		@Override
		public List<Frame> change(Map<Long, Mode> before, Map<Long, Mode> after) {
			Map<String, Long> wanted = new HashMap<>();
			after.forEach((instrument, mode) -> topics(instrument, mode).forEach(topic -> wanted.put(topic, instrument)));
			Set<String> gone = new LinkedHashSet<>(subscribed.keySet());
			gone.removeAll(wanted.keySet());
			Set<String> fresh = new LinkedHashSet<>(wanted.keySet());
			fresh.removeAll(subscribed.keySet());
			gone.forEach(topic -> {
				Long instrument = subscribed.remove(topic);
				if (topic.startsWith(FyersTopic.DEPTH)) {
					depths.remove(instrument);
				}
			});
			subscribed.putAll(wanted);
			List<Frame> frames = new ArrayList<>();
			frames(FyersWire.UNSUBSCRIBE, gone, frames);
			frames(FyersWire.SUBSCRIBE, fresh, frames);
			return frames;
		}

		private void frames(int type, Collection<String> names, List<Frame> frames) {
			List<String> all = List.copyOf(names);
			for (int i = 0; i < all.size(); i += CHUNK) {
				frames.add(new Frame.Binary(FyersWire.topics(type, all.subList(i, Math.min(all.size(), i + CHUNK)), token.length(),
						settings.source())));
			}
		}

		@Override
		public Message read(ByteBuffer binary, Instant receivedAt) {
			return switch (FyersWire.type(binary)) {
				case FyersWire.LOGIN -> loggedIn(FyersWire.reply(binary));
				case FyersWire.PRICES -> prices(FyersWire.prices(binary), receivedAt);
				case FyersWire.SUBSCRIBE, FyersWire.UNSUBSCRIBE -> FyersWire.reply(binary).done() ? Message.NOTHING
						: Message.notice("a subscription was not taken");
				case FyersWire.NOTICE -> {
					FyersWire.Notice notice = FyersWire.notice(binary);
					yield Message.notice(notice.text() + " (" + notice.code() + ")");
				}
				default -> Message.NOTHING;
			};
		}

		@Override
		public Message read(String text) {
			return Message.NOTHING; // prices and answers are all binary
		}

		private Message loggedIn(FyersWire.Reply reply) {
			if (!reply.done()) {
				return new Message(List.of(), List.of(), "the login was not accepted", true);
			}
			acknowledgeEvery = reply.acknowledgeEvery();
			ready = true;
			return Message.NOTHING;
		}

		private Message prices(FyersWire.Prices prices, Instant receivedAt) {
			List<Tick> ticks = new ArrayList<>(prices.records().size());
			for (Record r : prices.records()) {
				FyersTopic topic = topic(r);
				Long instrument = topic == null ? null : subscribed.get(topic.name());
				if (instrument == null) {
					continue; // nothing changed, or not watched any more
				}
				if (topic.isDepth()) {
					List<List<Depth>> depth = topic.depth();
					depths.put(instrument, depth);
					ticks.add(depthOnly(instrument, depth, receivedAt));
				} else {
					ticks.add(topic.tick(instrument, depths.get(instrument), receivedAt));
				}
			}
			List<Frame> replies = List.of();
			if (acknowledgeEvery > 0 && ++unacknowledged >= acknowledgeEvery) {
				unacknowledged = 0;
				replies = List.of(new Frame.Binary(FyersWire.acknowledge(prices.number())));
			}
			return new Message(ticks, replies, null, false);
		}

		/** The topic with the record's values in it; null when they change nothing. */
		private FyersTopic topic(Record r) {
			if (r.kind() == FyersWire.SNAPSHOT) {
				FyersTopic topic = new FyersTopic(r);
				topics.put(r.id(), topic);
				return topic;
			}
			FyersTopic topic = topics.get(r.id());
			return topic != null && topic.update(r.values()) ? topic : null;
		}

		/** The rest of the instrument's tick stays as it was (see {@link Tick#over}). */
		private static Tick depthOnly(long instrument, List<List<Depth>> depth, Instant receivedAt) {
			return new Tick(instrument, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
					depth.getFirst(), depth.getLast(), Mode.FULL, Tick.STREAM, receivedAt);
		}
	}
}
